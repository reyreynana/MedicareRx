/* =========================================================================
 * engine.js — the frontend's data engine
 * =========================================================================
 * WHAT THIS FILE IS
 *   Three layers, top to bottom:
 *
 *   1. BUSINESS LOGIC PORT (near the top)
 *      A faithful JavaScript port of the Java backend (src/pharmacy +
 *      src/security). Same class names, same methods, same messages — so
 *      the app behaves identically whether it runs on the Java server or
 *      entirely in the browser. This is what makes the app work when you
 *      just double-click index.html with no server at all.
 *
 *   2. LOCAL DATABASES (middle)
 *      StaffDB and PatientDB: the browser's localStorage acts as the app's
 *      database when no server is running. Sign-ups, patients, deletions
 *      persist across page reloads (per browser, per origin).
 *      LocalBackend ties the vault + inventory + prescriptions together.
 *
 *   3. API CLIENT (bottom)
 *      The `API` object every UI call goes through. On first use it probes
 *      GET /api/health: if the Java VaultServer answers, every call goes to
 *      the server (shared data for all users); otherwise it falls back to
 *      the local engine above. The UI never knows which one is running.
 *
 *   The API contract is the comment block just above `const LocalBackend`.
 *
 * HOW TO READ IT
 *   - Names mirror the Java originals: Medication -> Medication,
 *     VaultRepository -> VaultRepository, AISuggestionFactory -> …
 *   - Exceptions are Error subclasses with a `kind` field so the UI can
 *     branch on them (e.g. AllergyConflict vs InsufficientStock).
 *   - Java's "plain array + counter" pattern is replaced by JS arrays;
 *     the cap checks (30 staff / 100 patients) are kept.
 * ========================================================================= */
"use strict";

/* ========================= SECTION 1: TEXT UTILITIES ====================
 * Port of src/pharmacy/TextUtil.java — shared string helpers used by the
 * allergy scanner, the AI suggestions and the ID generators.
 * ======================================================================== */
const TextUtil = {
  /** True when s is null/undefined/whitespace-only. */
  isBlank(s) { return s == null || s.trim() === ""; },

  /** Strips characters that would break the '|' separated text files
   *  (mirrors TextUtil.clean in Java) and trims. */
  clean(s) {
    if (s == null) return "";
    return String(s).replace(/\|/g, "/").replace(/\r/g, " ").replace(/\n/g, " ").trim();
  },

  /** Formats a number with 1 decimal, dropping the ".0" (2.0 -> "2"). */
  fmt(v) {
    const r = Math.round(v * 10) / 10;                    // round to 1 decimal
    return (Math.abs(r % 1) < 1e-9) ? String(Math.round(r)) : String(r);
  },

  /** Splits "a; b, c" into lowercase trimmed tokens ["a","b","c"]. */
  tokens(s) {
    if (this.isBlank(s)) return [];
    return String(s).toLowerCase().split(/[;,]/).map(t => t.trim()).filter(t => t !== "");
  },

  /** True if two terms are equal or one contains the other (min length 3)
   *  — the "loose" match used for allergies and indications. */
  looseMatch(a, b) {
    if (a === b) return true;                             // exact match
    if (b.length >= 3 && a.includes(b)) return true;      // b inside a
    return a.length >= 3 && b.includes(a);                // a inside b
  },

  /** Joins array elements with ", ". */
  join(a) { return a.join(", "); },
};

/* ====================== SECTION 2: CUSTOM EXCEPTIONS ====================
 * JS equivalents of the Java exception classes. Each is an Error subclass
 * carrying a `kind` string; the UI and the API client use `kind` to pick
 * the right toast/alert ("Blocked: allergy conflict" etc.).
 * Message texts are copied verbatim from the Java classes so tests and UI
 * wording stay aligned.
 * ======================================================================== */
class PharmacyError extends Error {
  constructor(message, kind) { super(message); this.kind = kind; }
}
class AllergyConflictError extends PharmacyError {
  constructor(medicationName, allergen) {
    super("ALLERGY ALERT: " + medicationName + " conflicts with patient allergy (" + allergen + ")");
    this.kind = "AllergyConflict";
    this.medicationName = medicationName;
    this.allergen = allergen;
  }
}
class InsufficientStockError extends PharmacyError {
  constructor(medName, requested, available) {
    super("Insufficient stock for " + medName + ": requested " + requested + ", available " + available);
    this.kind = "InsufficientStock";
    this.requested = requested;
    this.available = available;
  }
}
class MedicationNotFoundError extends PharmacyError {
  constructor(id) {
    super("Medication not found: " + id);
    this.kind = "MedicationNotFound";
    this.medicationId = id;
  }
}
class DuplicateMedicationError extends PharmacyError {
  constructor(id) {
    super("Medication ID already exists: " + id);
    this.kind = "DuplicateMedication";
  }
}
class InvalidInputError extends PharmacyError {
  constructor(message) { super(message, "InvalidInput"); }
}

/* ====================== SECTION 3: MEDICATION HIERARCHY =================
 * Port of src/pharmacy/Medication.java + its three subclasses. The abstract
 * parent validates shared fields and stock movements; each subclass
 * overrides calculateDoseMg()/getDosingInstruction()/getAdministrationNote()
 * (this is the polymorphism the backend tests exercise).
 *   TabletMedication ....... fixed strength; child 50%, elderly 75%
 *   LiquidMedication ....... mg-per-kg, converted to ml by concentration
 *   InjectableMedication ... mg-per-kg, capped at a maximum single dose
 * ======================================================================== */
class Medication {
  constructor(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay) {
    if (TextUtil.isBlank(id)) throw new InvalidInputError("Medication ID cannot be empty.");
    if (TextUtil.isBlank(name)) throw new InvalidInputError("Medication name cannot be empty.");
    if (TextUtil.isBlank(ingredient)) throw new InvalidInputError("Active ingredient cannot be empty.");
    if (stock < 0) throw new InvalidInputError("Stock cannot be negative.");
    if (unitPrice < 0) throw new InvalidInputError("Price cannot be negative.");
    if (reorderLevel < 0) throw new InvalidInputError("Reorder level cannot be negative.");
    if (dosesPerDay < 1 || dosesPerDay > 6) throw new InvalidInputError("Doses per day must be 1-6.");
    this.id = TextUtil.clean(id);
    this.name = TextUtil.clean(name);
    this.ingredient = TextUtil.clean(ingredient);
    this.allergenTags = TextUtil.clean(allergenTags);
    this.indications = TextUtil.clean(indications);
    this.stock = stock;
    this.unitPrice = unitPrice;
    this.reorderLevel = reorderLevel;
    this.dosesPerDay = dosesPerDay;
  }

  addStock(qty) {
    if (qty <= 0) throw new InvalidInputError("Restock quantity must be positive.");
    this.stock += qty;
  }
  removeStock(qty) {
    if (qty <= 0) throw new InvalidInputError("Quantity must be positive.");
    if (qty > this.stock) throw new InsufficientStockError(this.name, qty, this.stock);
    this.stock -= qty;
  }
  isLowStock() { return this.stock <= this.reorderLevel; }

  static validatePatient(weightKg, ageYears) {
    if (weightKg < 1 || weightKg > 300) throw new InvalidInputError("Weight must be between 1 and 300 kg.");
    if (ageYears < 0 || ageYears > 120) throw new InvalidInputError("Age must be between 0 and 120.");
  }
  static round1(v) { return Math.round(v * 10) / 10.0; }

  toJSON() {
    const o = { id: this.id, name: this.name, ingredient: this.ingredient, allergenTags: this.allergenTags,
      indications: this.indications, stock: this.stock, unitPrice: this.unitPrice,
      reorderLevel: this.reorderLevel, dosesPerDay: this.dosesPerDay, type: this.getType() };
    Object.assign(o, this.extraFieldsJSON ? this.extraFieldsJSON() : {});
    return o;
  }
}

class TabletMedication extends Medication {
  constructor(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel,
              dosesPerDay, strengthMg, tabletsPerDose) {
    super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
    if (strengthMg <= 0) throw new InvalidInputError("Tablet strength must be positive.");
    if (tabletsPerDose <= 0) throw new InvalidInputError("Tablets per dose must be positive.");
    this.strengthMg = strengthMg;
    this.tabletsPerDose = tabletsPerDose;
  }
  getType() { return "TABLET"; }
  calculateDoseMg(weightKg, ageYears) {
    Medication.validatePatient(weightKg, ageYears);
    let dose = this.strengthMg * this.tabletsPerDose;
    if (ageYears < 12) dose = dose * 0.5;
    else if (ageYears >= 65) dose = dose * 0.75;
    return Medication.round1(dose);
  }
  getDosingInstruction(weightKg, ageYears) {
    const dose = this.calculateDoseMg(weightKg, ageYears);
    return "Take " + TextUtil.fmt(dose / this.strengthMg) + " tablet(s) (" + TextUtil.fmt(dose)
      + " mg) " + this.dosesPerDay + " time(s) daily.";
  }
  getAdministrationNote() {
    return "Give with a glass of water; confirm the patient can swallow tablets safely.";
  }
  extraFieldsJSON() { return { strengthMg: this.strengthMg, tabletsPerDose: this.tabletsPerDose }; }
}

class LiquidMedication extends Medication {
  constructor(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel,
              dosesPerDay, mgPerKg, concentrationMgPerMl) {
    super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
    if (mgPerKg <= 0) throw new InvalidInputError("mg per kg must be positive.");
    if (concentrationMgPerMl <= 0) throw new InvalidInputError("Concentration must be positive.");
    this.mgPerKg = mgPerKg;
    this.concentrationMgPerMl = concentrationMgPerMl;
  }
  getType() { return "LIQUID"; }
  calculateDoseMg(weightKg, ageYears) {
    Medication.validatePatient(weightKg, ageYears);
    return Medication.round1(this.mgPerKg * weightKg);
  }
  getDosingInstruction(weightKg, ageYears) {
    const dose = this.calculateDoseMg(weightKg, ageYears);
    return "Give " + TextUtil.fmt(dose / this.concentrationMgPerMl) + " ml (" + TextUtil.fmt(dose)
      + " mg) " + this.dosesPerDay + " time(s) daily.";
  }
  getAdministrationNote() {
    return "Measure with an oral syringe or dosing cup, not a household spoon; shake well before use.";
  }
  extraFieldsJSON() { return { mgPerKg: this.mgPerKg, concentrationMgPerMl: this.concentrationMgPerMl }; }
}

class InjectableMedication extends Medication {
  constructor(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel,
              dosesPerDay, mgPerKg, maxDoseMg) {
    super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
    if (mgPerKg <= 0) throw new InvalidInputError("mg per kg must be positive.");
    if (maxDoseMg <= 0) throw new InvalidInputError("Maximum dose must be positive.");
    this.mgPerKg = mgPerKg;
    this.maxDoseMg = maxDoseMg;
  }
  getType() { return "INJECTABLE"; }
  calculateDoseMg(weightKg, ageYears) {
    Medication.validatePatient(weightKg, ageYears);
    return Medication.round1(Math.min(this.mgPerKg * weightKg, this.maxDoseMg));
  }
  getDosingInstruction(weightKg, ageYears) {
    const dose = this.calculateDoseMg(weightKg, ageYears);
    const capped = (this.mgPerKg * weightKg > this.maxDoseMg) ? " (capped at maximum single dose)" : "";
    return "Inject " + TextUtil.fmt(dose) + " mg" + capped + ", " + this.dosesPerDay + " time(s) daily.";
  }
  getAdministrationNote() {
    return "Use aseptic technique; observe the patient for 30 minutes after injection.";
  }
  extraFieldsJSON() { return { mgPerKg: this.mgPerKg, maxDoseMg: this.maxDoseMg }; }
}

/* ======================= SECTION 4: ALLERGY SCANNER =====================
 * Port of src/pharmacy/AllergyScanner.java. A medication's ingredient,
 * name AND allergen tags are all checked against the patient's allergy
 * list with TextUtil.looseMatch — so "penicillin" cross-blocks
 * "Ceftriaxone Injection" (tagged penicillin-family), exactly like Java.
 * ======================================================================== */
const AllergyScanner = {
  scan(m, patientAllergies) {
    const patient = TextUtil.tokens(patientAllergies);
    const medTerms = TextUtil.tokens(m.ingredient + ";" + m.name + ";" + m.allergenTags);
    const hits = [];
    outer: for (const p of patient) {
      for (const t of medTerms) {
        if (TextUtil.looseMatch(t, p)) { hits.push(p); continue outer; }
      }
    }
    return hits;
  },
  checkOrThrow(m, patientAllergies) {
    const hits = this.scan(m, patientAllergies);
    if (hits.length > 0) throw new AllergyConflictError(m.name, TextUtil.join(hits));
  },
  scanInventory(inv, patientAllergies) {
    return inv.toArray()
      .map(m => {
        const hits = this.scan(m, patientAllergies);
        return hits.length > 0 ? m.id + " " + m.name + " -> " + TextUtil.join(hits) : null;
      })
      .filter(w => w !== null);
  },
};

/* ====================== SECTION 5: MEDICATION INVENTORY ================
 * Port of src/pharmacy/MedicationInventory.java — the formulary with live
 * stock. prescribe() runs the allergy scan BEFORE deducting stock, which
 * is the safety guarantee the whole app is built around. Seed data mirrors
 * src/pharmacy/medications.txt exactly (8 medications).
 * ======================================================================== */
class MedicationInventory {
  constructor() { this.items = []; }

  getCount() { return this.items.length; }
  add(m) {
    if (this.items.some(x => x.id.toLowerCase() === m.id.trim().toLowerCase()))
      throw new DuplicateMedicationError(m.id);
    this.items.push(m);
  }
  findById(id) {
    const key = (id == null ? "" : id).trim().toLowerCase();
    const m = this.items.find(x => x.id.toLowerCase() === key);
    if (!m) throw new MedicationNotFoundError(id);
    return m;
  }
  remove(id) {
    const idx = this.items.findIndex(x => x.id.toLowerCase() === (id || "").trim().toLowerCase());
    if (idx === -1) throw new MedicationNotFoundError(id);
    this.items.splice(idx, 1);
  }
  restock(id, qty) { this.findById(id).addStock(qty); }
  prescribe(id, patientAllergies, qty) {
    const m = this.findById(id);
    AllergyScanner.checkOrThrow(m, patientAllergies);
    m.removeStock(qty);
    return m;
  }
  toArray() { return this.items.slice(); }
  getLowStock() { return this.items.filter(m => m.isLowStock()); }

  /* Seed data mirrors src/pharmacy/medications.txt exactly. */
  loadSeed() {
    this.items = [
      new TabletMedication("M001", "Paracetamol 500mg", "paracetamol", "acetaminophen", "fever;pain;headache", 120, 0.30, 30, 4, 500.0, 2),
      new TabletMedication("M002", "Amoxicillin 500mg", "amoxicillin", "penicillin;beta-lactam", "infection;bacterial;sore throat", 60, 0.80, 20, 3, 500.0, 1),
      new TabletMedication("M003", "Ibuprofen 400mg", "ibuprofen", "nsaid;aspirin", "pain;inflammation;fever;headache", 8, 0.50, 25, 3, 400.0, 1),
      new LiquidMedication("M004", "Paracetamol Syrup", "paracetamol", "acetaminophen", "fever;pain", 15, 5.50, 10, 4, 15.0, 24.0),
      new LiquidMedication("M005", "Cetirizine Syrup", "cetirizine", "antihistamine", "allergy;rhinitis;itch", 20, 7.00, 8, 1, 0.2, 1.0),
      new InjectableMedication("M006", "Ceftriaxone Injection", "ceftriaxone", "cephalosporin;beta-lactam;penicillin", "infection;bacterial;pneumonia", 12, 12.00, 10, 1, 50.0, 2000.0),
      new InjectableMedication("M007", "Diclofenac Injection", "diclofenac", "nsaid", "pain;inflammation", 5, 4.50, 6, 1, 1.0, 75.0),
      new TabletMedication("M008", "Loratadine 10mg", "loratadine", "antihistamine", "allergy;rhinitis;itch", 40, 0.60, 15, 1, 10.0, 1),
    ];
  }

  static fromJSON(list) {
    const inv = new MedicationInventory();
    for (const f of list) {
      if (f.type === "TABLET") inv.add(new TabletMedication(f.id, f.name, f.ingredient, f.allergenTags, f.indications, f.stock, f.unitPrice, f.reorderLevel, f.dosesPerDay, f.strengthMg, f.tabletsPerDose));
      else if (f.type === "LIQUID") inv.add(new LiquidMedication(f.id, f.name, f.ingredient, f.allergenTags, f.indications, f.stock, f.unitPrice, f.reorderLevel, f.dosesPerDay, f.mgPerKg, f.concentrationMgPerMl));
      else if (f.type === "INJECTABLE") inv.add(new InjectableMedication(f.id, f.name, f.ingredient, f.allergenTags, f.indications, f.stock, f.unitPrice, f.reorderLevel, f.dosesPerDay, f.mgPerKg, f.maxDoseMg));
    }
    return inv;
  }
}

/* ===================== SECTION 6: AI SUGGESTION CLASSES ================
 * Port of src/pharmacy/AISuggestion.java + subclasses + factory.
 * generate() is a template method: common header/footer here, role-specific
 * buildContent() in each subclass. The "AI" is the rule-based expert system
 * from the Java side — Doctor plans block allergens and dose per patient,
 * Nurse plans give the administration checklist, Front-desk plans compute
 * restock orders and costs.
 * ======================================================================== */
class AISuggestion {
  constructor(patientId, patientName, age, weightKg, allergies, diagnosis) {
    if (TextUtil.isBlank(patientId)) throw new InvalidInputError("Patient ID cannot be empty.");
    if (TextUtil.isBlank(patientName)) throw new InvalidInputError("Patient name cannot be empty.");
    if (age < 0 || age > 120) throw new InvalidInputError("Age must be between 0 and 120.");
    if (weightKg < 1 || weightKg > 300) throw new InvalidInputError("Weight must be between 1 and 300 kg.");
    if (TextUtil.isBlank(diagnosis)) throw new InvalidInputError("Diagnosis / symptoms cannot be empty.");
    this.patientId = TextUtil.clean(patientId);
    this.patientName = TextUtil.clean(patientName);
    this.age = age;
    this.weightKg = weightKg;
    this.allergies = TextUtil.clean(allergies);
    this.diagnosis = TextUtil.clean(diagnosis);
    this.timestamp = new Date().toISOString().replace("T", " ").substring(0, 19);
    this.generatedText = "";
  }

  matchesIndication(m, diagnosisTokens) {
    const ind = TextUtil.tokens(m.indications);
    for (const d of diagnosisTokens)
      for (const i of ind)
        if (TextUtil.looseMatch(d, i)) return true;
    return false;
  }
  safeCandidates(inv) {
    const dx = TextUtil.tokens(this.diagnosis);
    return inv.toArray().filter(m =>
      this.matchesIndication(m, dx) &&
      AllergyScanner.scan(m, this.allergies).length === 0 &&
      m.stock > 0);
  }

  generate(inv) {
    const sb = [];
    sb.push("=== " + this.getTitle() + " ===");
    sb.push("Patient: " + this.patientName + " (" + this.patientId + "), " + this.age
      + " yrs, " + TextUtil.fmt(this.weightKg) + " kg");
    sb.push("Allergies: " + (this.allergies === "" ? "none recorded" : this.allergies));
    sb.push("Diagnosis / symptoms: " + this.diagnosis);
    sb.push("");
    sb.push(this.buildContent(inv));
    sb.push("");
    sb.push("NOTE: AI-generated suggestion. A licensed clinician must review it before use.");
    this.generatedText = sb.join("\n");
    return this.generatedText;
  }

  toJSON() {
    return { role: this.getRole(), title: this.getTitle(), patientId: this.patientId,
      patientName: this.patientName, age: this.age, weightKg: this.weightKg,
      allergies: this.allergies, diagnosis: this.diagnosis, timestamp: this.timestamp,
      text: this.generatedText };
  }
}

const DOCTOR_ADVICE = [
  ["fever", "Monitor temperature every 4 hours; encourage oral fluids and rest."],
  ["pain", "Reassess pain score at each visit; avoid combining multiple painkillers."],
  ["headache", "Rest in a quiet room; review if headache is severe or lasts more than 3 days."],
  ["infection", "Complete the full antibiotic course; review if no improvement in 48-72 hours."],
  ["allergy", "Avoid known triggers; seek urgent care for swelling or breathing difficulty."],
  ["inflammation", "Take anti-inflammatory medication with food; watch for stomach upset."],
];

class DoctorAISuggestion extends AISuggestion {
  getRole() { return "DOCTOR"; }
  getTitle() { return "AI Care Plan (Doctor)"; }
  buildContent(inv) {
    const sb = [];
    const dx = TextUtil.tokens(this.diagnosis);
    const all = inv.toArray();
    let safeCount = 0;

    sb.push("1) MEDICATION PLAN");
    for (const m of all) {
      if (!this.matchesIndication(m, dx)) continue;
      const hits = AllergyScanner.scan(m, this.allergies);
      if (hits.length > 0) {
        sb.push("  - [BLOCKED] " + m.name + ": conflicts with allergy (" + TextUtil.join(hits) + ")");
      } else if (m.stock === 0) {
        sb.push("  - [OUT OF STOCK] " + m.name);
      } else {
        safeCount++;
        sb.push("  - [SAFE] " + m.name + " (" + m.getType() + "): " + m.getDosingInstruction(this.weightKg, this.age));
      }
    }
    if (safeCount === 0) sb.push("  No safe in-stock medication matched. Consider specialist review.");

    sb.push("");
    sb.push("2) CARE PLAN");
    let adviceCount = 0;
    for (const [key, advice] of DOCTOR_ADVICE) {
      for (const d of dx) {
        if (TextUtil.looseMatch(d, key)) { sb.push("  - " + advice); adviceCount++; break; }
      }
    }
    if (adviceCount === 0) sb.push("  - Supportive care; reassess if symptoms persist.");
    if (this.age < 12) sb.push("  - Paediatric patient: doses reduced; confirm weight at each visit.");
    if (this.age >= 65) sb.push("  - Elderly patient: doses reduced; check kidney function and other medicines.");
    sb.push("  - Follow-up review in 3 days if symptoms persist.");
    return sb.join("\n");
  }
}

class NurseAISuggestion extends AISuggestion {
  getRole() { return "NURSE"; }
  getTitle() { return "AI Administration & Monitoring Checklist (Nurse)"; }
  buildContent(inv) {
    const sb = [];
    const safe = this.safeCandidates(inv);

    sb.push("1) BEFORE ADMINISTERING");
    sb.push("  - Verify the 5 rights: patient, drug, dose, route, time.");
    if (this.allergies === "") sb.push("  - No allergies recorded: confirm verbally with the patient.");
    else sb.push("  - Allergies on file (" + this.allergies + "): re-confirm before every dose.");

    sb.push("");
    sb.push("2) SAFE MEDICATION OPTIONS (doctor must order)");
    if (safe.length === 0) sb.push("  - None available. Inform the doctor.");
    for (const m of safe) {
      sb.push("  - " + m.name + ": " + m.getDosingInstruction(this.weightKg, this.age));
      sb.push("    " + m.getAdministrationNote());
    }

    const highRisk = this.age < 12 || this.age >= 65;
    sb.push("");
    sb.push("3) MONITORING");
    sb.push("  - Record vital signs " + (highRisk ? "every 2 hours" : "every 4 hours") + ".");
    sb.push("  - Watch for rash, swelling or breathing difficulty: stop and alert the doctor immediately.");
    return sb.join("\n");
  }
}

class FrontDeskAISuggestion extends AISuggestion {
  getRole() { return "FRONTDESK"; }
  getTitle() { return "AI Order Plan (Front Desk)"; }
  buildContent(inv) {
    const sb = [];
    const low = inv.getLowStock();
    let total = 0;

    sb.push("1) RESTOCK ORDER PLAN (target = 2 x reorder level)");
    if (low.length === 0) sb.push("  - All stock levels are healthy.");
    for (const m of low) {
      const qty = Math.max(m.reorderLevel * 2 - m.stock, 1);
      const cost = qty * m.unitPrice;
      total += cost;
      sb.push("  - ORDER " + qty + " x " + m.name + " (stock " + m.stock + "/" + m.reorderLevel
        + ") = RM " + TextUtil.fmt(cost));
    }
    if (low.length > 0) sb.push("  Estimated total: RM " + TextUtil.fmt(total));

    sb.push("");
    sb.push("2) VISIT READINESS");
    const ready = this.safeCandidates(inv).length;
    sb.push("  - " + ready + " in-stock medication option(s) match this visit.");
    if (ready === 0) sb.push("  - Alert the pharmacy: stock may be needed for this patient.");
    sb.push("  - Confirm the patient's allergy list is up to date at check-in.");
    return sb.join("\n");
  }
}

const AISuggestionFactory = {
  create(role, patientId, patientName, age, weightKg, allergies, diagnosis) {
    const r = (role == null ? "" : role).trim().toUpperCase();
    const Ctor = { DOCTOR: DoctorAISuggestion, NURSE: NurseAISuggestion, FRONTDESK: FrontDeskAISuggestion }[r];
    if (!Ctor) throw new InvalidInputError("Unknown role for AI suggestion: " + role);
    return new Ctor(patientId, patientName, age, weightKg, allergies, diagnosis);
  },
};

/* ======================= SECTION 7: ZERO-TRUST SECURITY ================
 * Port of src/security (Sections, Patient, role permissions,
 * VaultRepository). This is the heart of the app's access model:
 *   - Each role can see a fixed set of SECTIONS in a patient chart.
 *   - getRedactedPatientView() returns a COPY with disallowed sections
 *     replaced by the REDACTED marker (numbers become 0) AND records
 *     audit entries for every view, allowed or denied.
 *   - authorizeAiPlan() gates AI plan generation behind the same roles.
 * ======================================================================== */

/* Section names + the redaction marker (port of Sections.java). */
const Sections = {
  DEMOGRAPHICS: "DEMOGRAPHICS",            // id, name, age
  GENERAL_CLINICAL: "GENERAL_CLINICAL",    // diagnosis, weight, allergies
  PSYCHIATRIC_NOTES: "PSYCHIATRIC_NOTES",  // psychiatric notes
  REDACTED: "[REDACTED - INSUFFICIENT CLEARANCE]", // shown when blocked
};

/** Port of model/Patient.java — one chart with its allergies. */
class Patient {
  constructor(patientId, fullName, age, weightKg, generalDiagnosis, psychiatricNotes) {
    this.patientId = patientId;                 // "P-101"
    this.fullName = fullName;
    this.age = age;                             // 0 when redacted
    this.weightKg = weightKg;                   // 0.0 when redacted
    this.generalDiagnosis = generalDiagnosis;
    this.psychiatricNotes = psychiatricNotes;
    this.allergies = [];                        // max 15, no duplicates
  }
  /** Adds an allergy; false when the fixed array is full or duplicate. */
  addAllergy(allergen) {
    if (this.allergies.length >= 15) return false;                      // cap (Java parity)
    if (this.allergies.some(a => a.toLowerCase() === allergen.toLowerCase())) return false; // no dupes
    this.allergies.push(allergen);
    return true;
  }
}

/* Role permission table — mirrors what each Java subclass allows.
 * The staff objects created by sign-up carry the role NAME; this table
 * turns that name into actual permissions. */
const ROLE_STAFF = {
  ATTENDING_DOCTOR: {  // sees everything, can prescribe and generate plans
    sections: [Sections.DEMOGRAPHICS, Sections.GENERAL_CLINICAL, Sections.PSYCHIATRIC_NOTES],
    canWritePrescription: true, canGenerateAiPlan: true,
  },
  TRIAGE_NURSE: {      // clinical but no psychiatric notes; no prescribing
    sections: [Sections.DEMOGRAPHICS, Sections.GENERAL_CLINICAL],
    canWritePrescription: false, canGenerateAiPlan: true,
  },
  BILLING_OFFICER: {   // demographics only; no prescribing, no AI plans
    sections: [Sections.DEMOGRAPHICS],
    canWritePrescription: false, canGenerateAiPlan: false,
  },
};

/** Port of security/VaultRepository.java — patients, staff and the audit log. */
class VaultRepository {
  constructor() {
    this.patients = [];
    this.staff = [];
    this.logs = [];
    this.totalLogged = 0;
  }

  seedPatients() {
    const p1 = new Patient("P-101", "Adam Idris", 40, 62.5,
      "Community-acquired pneumonia", "Reports anxiety episodes; on CBT referral.");
    p1.addAllergy("Penicillin");

    const p2 = new Patient("P-102", "Nur Qaisara", 54, 84.0,
      "Unstable angina", "History of depression; sertraline 50mg.");
    p2.addAllergy("Aspirin");

    const p3 = new Patient("P-103", "Maya Karin", 27, 58.0,
      "Ankle fracture", "No psychiatric history recorded.");

    const p4 = new Patient("P-104", "David Lee", 66, 77.3,
      "Type 2 diabetes, hypertension", "Mild cognitive decline under observation.");
    p4.addAllergy("Penicillin");
    p4.addAllergy("Aspirin");

    this.patients.push(p1, p2, p3, p4);
  }

  addStaff(s) {
    if (s == null || this.staff.length >= 30) return false;
    this.staff.push(s);
    return true;
  }

  addPatient(p) {
    if (p == null || this.patients.length >= 100) return false;
    this.patients.push(p);
    return true;
  }

  findStaffById(id) {
    return this.staff.find(s => s.staffId.toLowerCase() === (id || "").toLowerCase()) || null;
  }
  findPatientById(id) {
    return this.patients.find(p => p.patientId.toLowerCase() === (id || "").toLowerCase()) || null;
  }
  getRoleOf(staff) {
    return staff ? (ROLE_STAFF[staff.role] || null) : null;
  }

  recordAudit(s, patientId, action, allowed) {
    this.totalLogged++;
    this.logs.push({
      logId: "LOG-" + this.totalLogged,
      staffId: s == null ? "UNKNOWN" : s.staffId,
      staffRole: s == null ? "UNKNOWN" : staffRoleLabel(s),
      patientId, action, accessGranted: allowed,
    });
    if (this.logs.length > 500) this.logs.shift();
  }

  getRedactedPatientView(staffId, patientId) {
    const s = this.findStaffById(staffId);
    const p = this.findPatientById(patientId);
    if (p == null) {
      this.recordAudit(s, patientId, "VIEW_CHART_NOT_FOUND", false);
      return null;
    }
    const role = this.getRoleOf(s);
    const demo = role != null && role.sections.includes(Sections.DEMOGRAPHICS);
    const clin = role != null && role.sections.includes(Sections.GENERAL_CLINICAL);
    const psy = role != null && role.sections.includes(Sections.PSYCHIATRIC_NOTES);

    this.recordAudit(s, patientId, "VIEW_CHART", demo);
    if (!clin) this.recordAudit(s, patientId, "ACCESS_DENIED_" + Sections.GENERAL_CLINICAL, false);
    if (!psy) this.recordAudit(s, patientId, "ACCESS_DENIED_" + Sections.PSYCHIATRIC_NOTES, false);

    const v = new Patient(p.patientId,
      demo ? p.fullName : Sections.REDACTED,
      demo ? p.age : 0,
      clin ? p.weightKg : 0.0,
      clin ? p.generalDiagnosis : Sections.REDACTED,
      psy ? p.psychiatricNotes : Sections.REDACTED);
    if (clin) for (const a of p.allergies) v.addAllergy(a);
    else v.addAllergy(Sections.REDACTED);
    return v;
  }

  authorizeAiPlan(staffId, patientId) {
    const s = this.findStaffById(staffId);
    const role = this.getRoleOf(s);
    const ok = s != null && role != null && role.canGenerateAiPlan && this.findPatientById(patientId) != null;
    this.recordAudit(s, patientId, ok ? "AI_CARE_PLAN_GENERATED" : "AI_CARE_PLAN_DENIED", ok);
    return ok;
  }
}

function staffRoleLabel(s) {
  if (s == null) return "UNKNOWN";
  return s.role;
}

/* ---------------- Local backend (used until the Java server exists) -------
 * API endpoints the frontend expects from src/server/VaultServer:
 *   GET  /api/health
 *   GET  /api/staff                       -> [{staffId,name,department,role}]
 *   POST /api/staff/signup                -> {fullName, role: doctor|nurse|billing} -> {staffId,...}
 *   DELETE /api/staff/{staffId}           -> {actingStaffId} (own account & last account rejected)
 *   GET  /api/patients?staffId=...        -> redacted patient list
 *   POST /api/patients                    -> {fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes}
 *   GET  /api/patients/{id}?staffId=...   -> redacted chart + full view for prescription
 *   POST /api/prescribe                   -> {staffId, patientId, medicationId, quantity}
 *   GET  /api/inventory
 *   POST /api/inventory/restock           -> {medicationId, quantity}
 *   POST /api/ai-plan                     -> {staffId, patientId, diagnosis}
 *   GET  /api/audit
 * When the server is absent, this local port serves identical responses.
 * -------------------------------------------------------------------------- */

/* ===================== SECTION 8: BROWSER DATABASES =====================
 * StaffDB and PatientDB — the app's "database" when running without the
 * Java server (double-clicked index.html). localStorage survives page
 * reloads and browser restarts, per browser + per origin.
 *
 * Both modules share the same three-behaviour shape:
 *   load() -> records from storage, or the demo seed on first run
 *   save(x)-> write records back (silently ignores storage failures)
 *   data .... plain JSON records (not class instances — localStorage
 *             only stores strings, so objects are serialised each save)
 *
 * When the Java server IS running, these are bypassed: the API client
 * at the bottom of this file talks to the server's shared databases
 * (data/*.json on disk) instead.
 * ======================================================================== */

/* Staff accounts database (key: "medicare.staff.v1"). */
const StaffDB = {
  KEY: "medicare.staff.v1",          // the localStorage key

  /** Returns stored staff records, or the demo seed on first run. */
  load() {
    try {
      const raw = localStorage.getItem(this.KEY);     // stored JSON text
      if (raw != null) {
        const data = JSON.parse(raw);                 // text -> object
        if (Array.isArray(data.staff)) return data.staff;
      }
    } catch (e) { /* corrupted store: fall back to seed below */ }
    // First run (or unreadable store): seed the demo accounts once.
    const seed = [
      { staffId: "S-001", name: "Dr. Chen", department: "Cardiology", role: "ATTENDING_DOCTOR" },
      { staffId: "S-002", name: "Nurse Shira", department: "Emergency", role: "TRIAGE_NURSE" },
      { staffId: "S-003", name: "Okafor", department: "Finance", role: "BILLING_OFFICER" },
    ];
    this.save(seed);                  // persist so the ids stay taken
    return seed;
  },

  /** Writes the staff records (silently ignores storage failures). */
  save(staff) {
    try {
      localStorage.setItem(this.KEY, JSON.stringify({ staff, savedAt: new Date().toISOString() }));
    } catch (e) { /* storage full or unavailable: keep working in memory */ }
  },
};

/* Patient charts database (key: "medicare.patients.v1"). */
const PatientDB = {
  KEY: "medicare.patients.v1",

  /** Rebuilds a Patient object (with its allergies) from a stored record. */
  toPatient(rec) {
    const p = new Patient(rec.patientId, rec.fullName, rec.age, rec.weightKg,
      rec.generalDiagnosis, rec.psychiatricNotes);
    for (const a of (rec.allergies || [])) p.addAllergy(a);
    return p;
  },

  /** Returns stored patient records, or the demo seed on first run. */
  load() {
    try {
      const raw = localStorage.getItem(this.KEY);     // stored JSON text
      if (raw != null) {
        const data = JSON.parse(raw);                 // text -> object
        if (Array.isArray(data.patients)) return data.patients;
      }
    } catch (e) { /* corrupted store: fall back to seed below */ }
    // First run (or unreadable store): seed the demo patients once.
    const seed = [
      { patientId: "P-101", fullName: "Adam Idris", age: 40, weightKg: 62.5,
        generalDiagnosis: "Community-acquired pneumonia", psychiatricNotes: "Reports anxiety episodes; on CBT referral.",
        allergies: ["Penicillin"] },
      { patientId: "P-102", fullName: "Nur Qaisara", age: 54, weightKg: 84.0,
        generalDiagnosis: "Unstable angina", psychiatricNotes: "History of depression; sertraline 50mg.",
        allergies: ["Aspirin"] },
      { patientId: "P-103", fullName: "Maya Karin", age: 27, weightKg: 58.0,
        generalDiagnosis: "Ankle fracture", psychiatricNotes: "No psychiatric history recorded.",
        allergies: [] },
      { patientId: "P-104", fullName: "David Lee", age: 66, weightKg: 77.3,
        generalDiagnosis: "Type 2 diabetes, hypertension", psychiatricNotes: "Mild cognitive decline under observation.",
        allergies: ["Penicillin", "Aspirin"] },
    ];
    this.save(seed);                  // persist so the ids stay taken
    return seed;
  },

  /** Writes the patient records (silently ignores storage failures). */
  save(patients) {
    try {
      localStorage.setItem(this.KEY, JSON.stringify({ patients, savedAt: new Date().toISOString() }));
    } catch (e) { /* storage full or unavailable: keep working in memory */ }
  },
};

/* ===================== SECTION 9: THE LOCAL BACKEND =====================
 * LocalBackend glues the pieces together for offline (no-server) mode:
 * the vault (staff+patients from the localStorage DBs), the seeded
 * inventory, and the pending-prescription queue. Its method signatures
 * match what the API client needs, so the two backends are interchangeable.
 * Called once at startup (app.js: LocalBackend.init()).
 * ======================================================================== */
const LocalBackend = {
  vault: null,              // VaultRepository (staff + patients + audit)
  inv: null,                // MedicationInventory (seeded formulary)
  suggestionLog: [],        // generated AI plans (this session)
  pendingRx: [],            // pending prescriptions (this session)
  rxCounter: 0,             // keeps RX ids increasing

  /** Wires up the vault + inventory for offline mode. */
  init() {
    this.vault = new VaultRepository();
    // Staff accounts and patient records come from their persistent
    // (localStorage) databases; inventory stays session-scoped like the Java demo.
    for (const s of StaffDB.load()) this.vault.addStaff(s);
    for (const p of PatientDB.load()) this.vault.addPatient(PatientDB.toPatient(p));
    this.inv = new MedicationInventory();
    this.inv.loadSeed();
    this.pendingRx = [];
    this.rxCounter = 0;
  },

  redactedPatient(staffId, patientId) {
    return this.vault.getRedactedPatientView(staffId, patientId);
  },

  prescribe(staffId, patientId, medicationId, quantity) {
    const s = this.vault.findStaffById(staffId);
    const role = this.vault.getRoleOf(s);
    if (s == null || role == null || !role.canWritePrescription) {
      this.vault.recordAudit(s, patientId, "PRESCRIBE_DENIED", false);
      throw new PharmacyError("Only an attending doctor can write a prescription.", "Forbidden");
    }
    const p = this.vault.findPatientById(patientId);
    if (p == null) {
      this.vault.recordAudit(s, patientId, "PRESCRIBE_NOT_FOUND", false);
      throw new MedicationNotFoundError(patientId);
    }
    const allergies = p.allergies.join("; ");
    const m = this.inv.prescribe(medicationId, allergies, quantity);
    this.vault.recordAudit(s, patientId, "PRESCRIBE", true);
    this.rxCounter++;
    this.pendingRx.push({
      rxId: "RX-" + this.rxCounter,
      patientId: p.patientId,
      patientName: p.fullName,
      medicationName: m.name,
      quantity: quantity,
      dose: m.getDosingInstruction(p.weightKg, p.age),
      timestamp: new Date().toISOString().replace("T", " ").substring(0, 16),
      status: "PENDING",
    });
    return m;
  },

  /** Marks a pending prescription as collected. */
  collectRx(rxId) {
    const rx = this.pendingRx.find(r => r.rxId === rxId && r.status === "PENDING");
    if (!rx) throw new InvalidInputError("Pending prescription not found: " + rxId);
    rx.status = "COLLECTED";
    return rx;
  },

  /** Adds a new patient with the next free P-XXX id; persists to PatientDB. */
  addPatient(fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes) {
    if (TextUtil.isBlank(fullName)) throw new InvalidInputError("Full name cannot be empty.");
    const cleanName = TextUtil.clean(fullName);
    if (cleanName.length < 2) throw new InvalidInputError("Full name must be at least 2 characters.");
    const cleanDx = TextUtil.clean(generalDiagnosis);
    if (TextUtil.isBlank(cleanDx)) throw new InvalidInputError("General diagnosis cannot be empty.");
    const ageNum = parseInt(age, 10);
    if (!Number.isInteger(ageNum) || ageNum < 0 || ageNum > 120) {
      throw new InvalidInputError("Age must be a whole number between 0 and 120.");
    }
    const weightNum = parseFloat(weightKg);
    if (isNaN(weightNum) || weightNum < 1 || weightNum > 300) {
      throw new InvalidInputError("Weight must be between 1 and 300 kg.");
    }
    const notes = TextUtil.isBlank(psychiatricNotes) ? "No psychiatric history recorded." : TextUtil.clean(psychiatricNotes);

    // Allergies: split "penicillin; aspirin" into trimmed, non-empty, de-duplicated terms.
    const allergyList = TextUtil.tokens(allergies == null ? "" : String(allergies))
      .map(t => t.charAt(0).toUpperCase() + t.slice(1));

    // Generate the next id in the P-XXX format, skipping ids already taken.
    const taken = new Set(this.vault.patients.map(p => p.patientId.toUpperCase()));
    let n = this.vault.patients.length + 1;
    while (taken.has("P-" + String(n).padStart(3, "0"))) n++;
    const patientId = "P-" + String(n).padStart(3, "0");

    const p = new Patient(patientId, cleanName, ageNum, weightNum, cleanDx, notes);
    for (const a of allergyList) p.addAllergy(a);
    if (!this.vault.addPatient(p)) throw new InvalidInputError("Patient registry is full (100 records).");

    // Persist the new record (plain data, not the Patient object).
    PatientDB.save(this.vault.patients.map(x => ({
      patientId: x.patientId, fullName: x.fullName, age: x.age, weightKg: x.weightKg,
      generalDiagnosis: x.generalDiagnosis, psychiatricNotes: x.psychiatricNotes,
      allergies: x.allergies.slice(),
    })));
    return p;
  },

  /** Creates a new staff account with the next free S-XXX id. */
  signupStaff(fullName, role) {
    if (TextUtil.isBlank(fullName)) throw new InvalidInputError("Full name cannot be empty.");
    const clean = TextUtil.clean(fullName);
    if (clean.length < 2) throw new InvalidInputError("Full name must be at least 2 characters.");
    const ROLE_MAP = {
      doctor: "ATTENDING_DOCTOR",
      nurse: "TRIAGE_NURSE",
      billing: "BILLING_OFFICER",
    };
    const key = (role || "").trim().toLowerCase();
    if (!ROLE_MAP[key]) throw new InvalidInputError("Role must be doctor, nurse or billing.");

    // Generate the next id in the S-XXX format, skipping ids already taken.
    const taken = new Set(this.vault.staff.map(s => s.staffId.toUpperCase()));
    let n = this.vault.staff.length + 1;
    while (taken.has("S-" + String(n).padStart(3, "0"))) n++;
    const staffId = "S-" + String(n).padStart(3, "0");

    const DEPARTMENTS = {
      ATTENDING_DOCTOR: "General",
      TRIAGE_NURSE: "General",
      BILLING_OFFICER: "Finance",
    };
    const staff = { staffId, name: clean, department: DEPARTMENTS[ROLE_MAP[key]], role: ROLE_MAP[key] };
    this.vault.addStaff(staff);
    StaffDB.save(this.vault.staff);
    return staff;
  },

  /** Deletes a staff account by id. Fails for unknown ids, the last remaining account, or the caller's own id. */
  deleteStaff(staffId, actingStaffId) {
    const idx = this.vault.staff.findIndex(s => s.staffId.toLowerCase() === (staffId || "").toLowerCase());
    if (idx === -1) throw new MedicationNotFoundError(staffId);
    if (this.vault.staff.length <= 1) {
      throw new InvalidInputError("Cannot delete the last remaining staff account.");
    }
    const target = this.vault.staff[idx];
    if (actingStaffId && target.staffId.toLowerCase() === actingStaffId.toLowerCase()) {
      throw new InvalidInputError("You cannot delete the account you are signed in with. Sign out first.");
    }
    this.vault.staff.splice(idx, 1);
    StaffDB.save(this.vault.staff);
    return target;
  },

  aiPlan(staffId, patientId, diagnosis) {
    const s = this.vault.findStaffById(staffId);
    const role = this.vault.getRoleOf(s);
    const p = this.vault.findPatientById(patientId);
    if (s == null || p == null) throw new MedicationNotFoundError(patientId);

    const auth = this.vault.authorizeAiPlan(staffId, patientId);
    if (!auth) {
      const t = (role && role.canGenerateAiPlan === false)
        ? "Billing officers are not authorised to generate AI care plans."
        : "AI care plan request denied for this staff role.";
      throw new PharmacyError(t, "Forbidden");
    }

    const map = { ATTENDING_DOCTOR: "DOCTOR", TRIAGE_NURSE: "NURSE", BILLING_OFFICER: "FRONTDESK" };
    const sug = AISuggestionFactory.create(map[p ? s.role : s.role] || s.role,
      p.patientId, p.fullName, p.age, p.weightKg, p.allergies.join("; "), diagnosis);
    sug.generate(this.inv);
    this.suggestionLog.push(sug);
    return sug;
  },
};

/* ===================== SECTION 10: THE API CLIENT =======================
 * `API` is the single door between the UI (app.js) and whichever backend
 * is active:
 *
 *   - probe(): on first call it fetches GET {origin}/api/health (800ms
 *     timeout). The Java VaultServer answers 200 -> live mode; anything
 *     else -> offline mode with LocalBackend. The result is cached.
 *
 *   - Every method below follows the same pattern:
 *       if (live)  -> fetch() to the server, convert HTTP errors into
 *                     PharmacyError (message + kind) so the UI handles
 *                     them exactly like the local engine's exceptions
 *       otherwise  -> call the same operation on LocalBackend
 *
 *   The UI therefore never branches on "am I online?" — it just calls
 *   API.prescribe(...) and shows whatever comes back.
 * ======================================================================== */
const API = (() => {
  const BASE = (location.origin || "http://localhost:8000").replace(/\/$/, "");
  let live = null; // null = unknown, true = Java server, false = local engine

  async function probe() {
    if (live !== null) return live;
    try {
      const ctrl = new AbortController();
      const timer = setTimeout(() => ctrl.abort(), 800);
      const res = await fetch(BASE + "/api/health", { signal: ctrl.signal });
      clearTimeout(timer);
      live = res.ok;
    } catch (e) { live = false; }
    return live;
  }

  async function getJSON(path) {
    if (await probe()) {
      const res = await fetch(BASE + path);
      if (!res.ok) throw new Error("GET " + path + " -> HTTP " + res.status);
      return res.json();
    }
    return null;
  }

  return {
    probe,
    isLive() { return live === true; },

    async getPatients(staffId) {
      const liveData = await getJSON("/api/patients?staffId=" + encodeURIComponent(staffId));
      if (liveData) return liveData;
      return LocalBackend.vault.patients.map(p => {
        const r = LocalBackend.redactedPatient(staffId, p.patientId);
        return { patientId: r.patientId, fullName: r.fullName, age: r.age, redacted: r.fullName === Sections.REDACTED };
      });
    },

    async getPatient(staffId, patientId) {
      const liveData = await getJSON("/api/patients/" + encodeURIComponent(patientId) + "?staffId=" + encodeURIComponent(staffId));
      if (liveData) return liveData;
      return LocalBackend.redactedPatient(staffId, patientId);
    },

    async addPatient(fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/patients", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Add patient failed (HTTP " + res.status + ")", body.kind || "Error");
        return body;
      }
      const p = LocalBackend.addPatient(fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes);
      return { patientId: p.patientId, fullName: p.fullName };
    },

    async getInventory() {
      const liveData = await getJSON("/api/inventory");
      if (liveData) return MedicationInventory.fromJSON(liveData);
      return LocalBackend.inv;
    },

    async prescribe(staffId, patientId, medicationId, quantity) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/prescribe", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ staffId, patientId, medicationId, quantity }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Prescription failed (HTTP " + res.status + ")", body.kind || "Error");
        // Live mode: return the server's medication record as a plain object
        // (name/stock are all the UI needs; the engine's Medication constructor
        // rejects placeholder values, so no local Medication is built).
        return body.medication || { id: medicationId, name: medicationId, stock: 0 };
      }
      return LocalBackend.prescribe(staffId, patientId, medicationId, quantity);
    },

    async restock(medicationId, quantity) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/inventory/restock", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ medicationId, quantity }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Restock failed (HTTP " + res.status + ")", body.kind || "Error");
        return;
      }
      LocalBackend.inv.restock(medicationId, quantity);
    },

    async collectRx(rxId) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/prescriptions/collect", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ rxId }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Collect failed (HTTP " + res.status + ")", body.kind || "Error");
        return;
      }
      LocalBackend.collectRx(rxId);
    },

    async signup(fullName, role) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/staff/signup", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ fullName, role }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Sign-up failed (HTTP " + res.status + ")", body.kind || "Error");
        return body;
      }
      return LocalBackend.signupStaff(fullName, role);
    },

    async getStaff() {
      const liveData = await getJSON("/api/staff");
      if (liveData) return liveData;
      return LocalBackend.vault.staff;
    },

    async deleteStaff(staffId, actingStaffId) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/staff/" + encodeURIComponent(staffId), {
          method: "DELETE",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ actingStaffId }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "Delete failed (HTTP " + res.status + ")", body.kind || "Error");
        return;
      }
      LocalBackend.deleteStaff(staffId, actingStaffId);
    },

    async aiPlan(staffId, patientId, diagnosis) {
      if (await probe()) {
        const res = await fetch(BASE + "/api/ai-plan", {
          method: "POST", headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ staffId, patientId, diagnosis }),
        });
        const body = await res.json().catch(() => ({}));
        if (!res.ok) throw new PharmacyError(body.error || "AI plan failed (HTTP " + res.status + ")", body.kind || "Error");
        return body;
      }
      return LocalBackend.aiPlan(staffId, patientId, diagnosis).toJSON();
    },

    async getAudit() {
      const liveData = await getJSON("/api/audit");
      if (liveData) return liveData;
      return LocalBackend.vault.logs;
    },
  };
})();
