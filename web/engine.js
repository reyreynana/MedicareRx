/* =========================================================================
 * engine.js — the frontend's API client (thin client, server-required)
 * =========================================================================
 * WHAT THIS FILE IS
 *   The single door between the UI (app.js) and the Java backend
 *   (src/server/VaultServer). ALL business logic — the medication
 *   hierarchy, allergy scanning, dosing, the AI suggestions and the
 *   zero-trust redaction/audit rules — lives in the Java code. This file
 *   contains NO business logic and NO local data storage: if the Java
 *   server is not running, the app does not work (a clear message is
 *   shown instead of silently falling back).
 *
 * CONTENTS
 *   1. Error types ....... PharmacyError and friends, so the UI can branch
 *                          on the server's `kind` field (AllergyConflict,
 *                          InsufficientStock, Forbidden, …).
 *   2. Role permissions .. a small table mirroring what the server enforces,
 *                          used only to tailor the UI (hide the AI nav for
 *                          billing officers etc.). The server remains the
 *                          authority — it re-checks every request.
 *   3. Display helpers ... tag/stock formatting for inventory rows.
 *   4. API client ........ one async method per REST endpoint; every call
 *                          goes to the Java server and surfaces its errors.
 *
 * THE API CONTRACT (served by VaultServer.java)
 *   GET    /api/health                      -> {"status":"ok"}
 *   GET    /api/staff                       -> all staff accounts
 *   POST   /api/staff/signup                -> create account {fullName, role}
 *   DELETE /api/staff/{id}                  -> delete account (own/last blocked)
 *   GET    /api/patients?staffId=X          -> patient list, redacted to role
 *   POST   /api/patients                    -> add patient (next P-XXX id)
 *   GET    /api/patients/{id}?staffId=X     -> one chart, redacted to role
 *   POST   /api/prescribe                   -> dispense (allergy+stock+permission)
 *   GET    /api/inventory                   -> full formulary with stock
 *   POST   /api/inventory/restock           -> add stock
 *   GET    /api/prescriptions               -> PENDING prescriptions only
 *   POST   /api/prescriptions/collect       -> mark one as collected
 *   POST   /api/ai-plan                     -> role-specific AI care plan
 *   GET    /api/audit                       -> the security log entries
 *
 *   Errors arrive as {error: message, kind: class} with HTTP status codes
 *   (400 invalid, 403 forbidden, 404 not found, 409 conflict, 500 error).
 * ========================================================================= */
"use strict";

/* ========================= SECTION 1: ERROR TYPES =======================
 * Mirrors of the Java custom exceptions. Each carries a `kind` string the
 * UI branches on; the message text comes straight from the server.
 * ======================================================================== */
class PharmacyError extends Error {
  constructor(message, kind) { super(message); this.kind = kind || "Error"; }
}

/* ===================== SECTION 2: ROLE PERMISSIONS ======================
 * A presentation-only copy of what the server's StaffAccount subclasses
 * allow. Used to tailor the UI (e.g. hide "AI Care Plan" for billing).
 * The SERVER re-checks every request — this table cannot grant anything.
 * ======================================================================== */
const REDACTED = "[REDACTED - INSUFFICIENT CLEARANCE]";

const ROLE_STAFF = {
  ATTENDING_DOCTOR: {
    sections: ["DEMOGRAPHICS", "GENERAL_CLINICAL", "PSYCHIATRIC_NOTES"],
    canWritePrescription: true, canGenerateAiPlan: true,
  },
  TRIAGE_NURSE: {
    sections: ["DEMOGRAPHICS", "GENERAL_CLINICAL"],
    canWritePrescription: false, canGenerateAiPlan: true,
  },
  BILLING_OFFICER: {
    sections: ["DEMOGRAPHICS"],
    canWritePrescription: false, canGenerateAiPlan: false,
  },
};

/* ===================== SECTION 3: DISPLAY HELPERS =======================
 * Pure formatting used by the inventory/prescribe views. No logic beyond
 * presentation — every decision (low stock, dose, safety) is the server's.
 * ======================================================================== */

/** Formats a number with 1 decimal, dropping the ".0" (2.0 -> "2"). */
const TextUtil = {
  fmt(v) {
    const r = Math.round(v * 10) / 10;                    // round to 1 decimal
    return (Math.abs(r % 1) < 1e-9) ? String(Math.round(r)) : String(r);
  },
};

/** Coloured type pill for a medication row (TABLET/LIQUID/INJECTABLE). */
function typeTag(type) {
  const tone = type === "TABLET" ? "blue" : type === "LIQUID" ? "green" : "amber";
  return `<span class="tag ${tone}">${String(type)}</span>`;
}

/** Stock pill: red when out, amber when at/below reorder, green otherwise.
 *  The threshold decision (isLowStock) was already made by the server,
 *  which sends stock + reorderLevel on every medication record. */
function stockTag(m) {
  if (m.stock === 0) return `<span class="tag red">OUT OF STOCK</span>`;
  if (m.stock <= m.reorderLevel) return `<span class="tag amber">LOW ${m.stock}/${m.reorderLevel}</span>`;
  return `<span class="tag green">${m.stock} in stock</span>`;
}

/* ======================== SECTION 4: THE API CLIENT =====================
 * Every method fetches the Java server and converts HTTP errors into
 * PharmacyError so the UI handles them uniformly. There is NO offline
 * fallback: if the server is down, calls fail with a clear message.
 * ======================================================================== */
const API = (() => {
  const BASE = (location.origin || "http://localhost:8000").replace(/\/$/, "");
  let live = null; // null = unknown, true = server reachable

  /** Probes GET /api/health once (short timeout). Caches the result. */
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

  /** GET helper: returns parsed JSON, or throws the offline error when the
   *  server is unreachable (a mid-session failure resets the cached probe). */
  async function getJSON(path) {
    if (!(await probe())) throw offlineError();
    let res;
    try {
      res = await fetch(BASE + path);
    } catch (e) {
      live = false; // server went down mid-session: reset the cached probe
      throw offlineError();
    }
    if (!res.ok) throw new Error("GET " + path + " -> HTTP " + res.status);
    return res.json();
  }

  /** POST/DELETE helper with a JSON body; converts errors to PharmacyError. */
  async function send(method, path, body) {
    if (!(await probe())) throw offlineError();
    let res;
    try {
      res = await fetch(BASE + path, {
        method,
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(body),
      });
    } catch (e) {
      live = false; // server went down mid-session: reset the cached probe
      throw offlineError();
    }
    const parsed = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new PharmacyError(parsed.error || (method + " " + path + " failed (HTTP " + res.status + ")"),
        parsed.kind || "Error");
    }
    return parsed;
  }

  return {
    probe,
    isLive() { return live === true; },

    /* ---- staff ---- */
    async getStaff() {
      const data = await getJSON("/api/staff");
      return data;
    },
    async signup(fullName, role) { return send("POST", "/api/staff/signup", { fullName, role }); },
    async deleteStaff(staffId, actingStaffId) {
      return send("DELETE", "/api/staff/" + encodeURIComponent(staffId), { actingStaffId });
    },

    /* ---- patients ---- */
    async getPatients(staffId) {
      const data = await getJSON("/api/patients?staffId=" + encodeURIComponent(staffId));
      return data;
    },
    async getPatient(staffId, patientId) {
      const data = await getJSON("/api/patients/" + encodeURIComponent(patientId)
        + "?staffId=" + encodeURIComponent(staffId));
      return data;
    },
    async addPatient(fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes) {
      return send("POST", "/api/patients",
        { fullName, age, weightKg, generalDiagnosis, allergies, psychiatricNotes });
    },

    /* ---- prescribing ---- */
    async prescribe(staffId, patientId, medicationId, quantity) {
      const body = await send("POST", "/api/prescribe",
        { staffId, patientId, medicationId, quantity });
      return body.medication || { id: medicationId, name: medicationId };
    },
    async collectRx(rxId) { return send("POST", "/api/prescriptions/collect", { rxId }); },
    async getPendingRx() {
      const data = await getJSON("/api/prescriptions");
      return data;
    },

    /* ---- inventory ---- */
    async getInventory() {
      const data = await getJSON("/api/inventory");
      return data; // array of plain medication records from the server
    },
    async restock(medicationId, quantity) {
      return send("POST", "/api/inventory/restock", { medicationId, quantity });
    },

    /* ---- AI plans + audit ---- */
    async aiPlan(staffId, patientId, diagnosis) {
      return send("POST", "/api/ai-plan", { staffId, patientId, diagnosis });
    },
    async allergyScan(staffId, patientId) {
      const data = await getJSON("/api/allergy-scan?staffId=" + encodeURIComponent(staffId)
        + "&patientId=" + encodeURIComponent(patientId));
      return data; // array of warning strings from the Java AllergyScanner
    },
    async doseCheck(staffId, patientId, medicationId) {
      // Stored-patient form: the server reads weight/age from the chart.
      const data = await getJSON("/api/dose-check?staffId=" + encodeURIComponent(staffId)
        + "&patientId=" + encodeURIComponent(patientId)
        + "&medicationId=" + encodeURIComponent(medicationId));
      return data; // {dose, valid, administration} from the Java polymorphism
    },
    async doseCalculator(staffId, medicationId, weight, age) {
      // Ad-hoc form for the inventory dose calculator (no stored patient).
      const data = await getJSON("/api/dose-check?staffId=" + encodeURIComponent(staffId)
        + "&medicationId=" + encodeURIComponent(medicationId)
        + "&weight=" + encodeURIComponent(weight) + "&age=" + encodeURIComponent(age));
      return data;
    },
    async getAudit() {
      const data = await getJSON("/api/audit");
      return data;
    },
  };

  /** The error thrown when the Java server is unreachable. */
  function offlineError() {
    return new PharmacyError(
      "The Java server is not running. Start it with run-server.bat and reload this page.",
      "ServerUnreachable");
  }
})();
