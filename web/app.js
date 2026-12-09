/* =========================================================================
 * app.js — the UI layer of MediCare Rx
 * =========================================================================
 * WHAT THIS FILE IS
 *   All screens and interactions. It knows nothing about HTTP or storage —
 *   every data question goes through the `API` object from engine.js, which
 *   transparently picks the Java server or the local engine.
 *
 * MAP OF THIS FILE (each section has a banner like this one)
 *   1. SETUP ......... DOM shorthands, display-name tables, app state
 *   2. HELPERS ....... escaping, name formatting, toasts, error boxes, tags
 *   3. BOOT & LOGIN .. startup, sign-in, sign-up screens
 *   4. NAVIGATION .... top-bar buttons -> view functions
 *   5. VIEWS (one function per screen):
 *        Dashboard ... stats + pending prescriptions + security events
 *        Patients .... list + add-patient form + per-patient chart
 *        Prescribe ... dispense form + live safety-check panel
 *        Inventory ... formulary table + restock + dose calculator
 *        AI Care Plan  patient/diagnosis form + generated plan display
 *        Staff ....... account list + delete (doctors only)
 *        Audit Log ... the security ledger table
 *   6. SHARED PATTERNS
 *        - Views render by setting #main.innerHTML, then binding events.
 *        - Every await is wrapped in try/catch -> showError() prints the
 *          message from whichever backend answered.
 *        - Role gates: state.role comes from engine.js's ROLE_STAFF table;
 *          billing hides AI nav, non-doctors get blocked from prescribing.
 *
 * THE OTHER FILES
 *   index.html .. static skeleton: login/app screens and the nav bar
 *   style.css ... every visual rule (no inline styles)
 *   engine.js ... data engine: business logic + databases + API client
 * ========================================================================= */
"use strict";

(() => {
  /* ===================== SECTION 1: SETUP ==============================
   * Shorthands and constants used by every view below.
   * ==================================================================== */

  /** querySelector shorthand — $("#id") finds one element. */
  const $ = (sel, root) => (root || document).querySelector(sel);
  /** querySelectorAll shorthand — $$(".x") finds all, as a real array. */
  const $$ = (sel, root) => Array.from((root || document).querySelectorAll(sel));
  /** HTML-escapes any value before it goes into innerHTML (XSS safety). */
  const esc = (s) => String(s == null ? "" : s)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");

  /** The redaction marker — matches the marker the Java server sends. */
  const REDACTED = "[REDACTED - INSUFFICIENT CLEARANCE]";

  /* Full display names for the three demo staff, keyed by staff id.
   * (Presentation only — the backend still uses S-001/S-002/S-003.) */
  const STAFF_NAMES = {
    "S-001": "Dr Chen Ming Ee",
    "S-002": "Nurse Shira",
    "S-003": "Ms Okafor Gerand",
  };
  /* Short display names for the badge / welcome line. */
  const STAFF_SHORT = {
    "S-001": "Dr Chen",
    "S-002": "Nurse Shira",
    "S-003": "Ms Okafor",
  };
  /* Title prefixes per role — used for accounts created via sign-up,
   * whose names are not in the tables above. */
  const ROLE_TITLES = {
    ATTENDING_DOCTOR: { prefix: "Dr",  full: "Dr",  short: "Dr" },
    TRIAGE_NURSE:     { prefix: "Nurse", full: "Nurse", short: "Nurse" },
    BILLING_OFFICER:  { prefix: "Ms",   full: "Ms",  short: "Ms" },
  };

  /* Global app state — the only mutable data in the UI layer. */
  const state = {
    staff: null,        // the signed-in staff record (or null)
    role: null,         // ROLE_STAFF permissions entry for that staff
    view: "dashboard",  // which view is currently shown
    lastAiPlan: null,   // last generated AI plan (unused by views directly)
  };

  /* ===================== SECTION 2: HELPERS ============================
   * Small pure functions + UI feedback utilities shared by all views.
   * ==================================================================== */
  /** True when a chart field is the redaction marker. */
  function isRedacted(v) { return v === REDACTED; }

  /** Full display name ("Dr Chen Ming Ee") for any staff record. */
  function staffName(staff) {
    if (STAFF_NAMES[staff.staffId]) return STAFF_NAMES[staff.staffId];  // demo staff
    return prefixName(staff.name, (ROLE_TITLES[staff.role] || {}).prefix); // signed-up staff
  }

  /** Short display name ("Dr Chen") for the badge / welcome line. */
  function staffShort(staff) {
    if (STAFF_NAMES[staff.staffId]) return STAFF_SHORT[staff.staffId];
    const lastWord = staff.name.trim().split(/\s+/).pop() || staff.name; // surname
    return prefixName(lastWord, (ROLE_TITLES[staff.role] || {}).short);
  }

  /** Display name for a staff id (audit log rows, staff table).
   *  Checks the demo-name table first, then the server staff cache. */
  function staffLabel(staffId) {
    if (STAFF_NAMES[staffId]) return STAFF_NAMES[staffId];
    // Staff fetched from the server (includes accounts created via sign-up).
    if (liveStaffRecords[staffId]) return liveStaffRecords[staffId].name;
    return staffId;                                      // unknown id: show it raw
  }

  /* Cache of the server's staff registry — lets staffLabel() resolve names
   * for accounts created via sign-up. */
  const liveStaffRecords = {};

  /** Refreshes the server staff cache. */
  async function loadLiveStaff() {
    try {
      const staff = await API.getStaff();
      for (const s of staff) liveStaffRecords[s.staffId] = s;
    } catch (e) { /* cache stays as-is */ }
  }

  /** Adds a title prefix unless the name already starts with it (or a synonym). */
  function prefixName(name, title) {
    const n = (name || "").trim();
    if (!title) return n;
    const synonyms = { "Dr": ["dr", "dr."], "Nurse": ["nurse"], "Ms": ["ms", "ms.", "mr", "mr.", "mrs", "mrs."] };
    const first = (n.split(/\s+/)[0] || "").toLowerCase().replace(/\.$/, "");
    const list = synonyms[title] || [title.toLowerCase()];
    if (list.includes(first)) return n;
    return title + " " + n;
  }

  function fmtMoney(v) {
    return "RM " + (Math.round(v * 100) / 100).toFixed(2);
  }

  function toast(msg, tone) {
    const host = $("#toast-host");
    const el = document.createElement("div");
    el.className = "toast" + (tone ? " " + tone : "");
    el.textContent = msg;
    host.appendChild(el);
    setTimeout(() => { el.style.opacity = "0"; el.style.transition = "opacity .4s"; }, 3200);
    setTimeout(() => el.remove(), 3700);
  }

  function showError(container, err) {
    const div = document.createElement("div");
    div.className = "alert error";
    div.textContent = err && err.message ? err.message : String(err);
    container.prepend(div);
    setTimeout(() => div.remove(), 6000);
  }

  /* typeTag() and stockTag() come from engine.js — they work on the plain
   * medication records the server sends (stock + reorderLevel fields). */

  /* ===================== SECTION 3: BOOT & LOGIN =======================
   * Runs once on DOMContentLoaded: probe for the Java server (the app
   * REQUIRES it — there is no offline mode), then wire the login /
   * sign-up / logout screens.
   * ==================================================================== */

  /* One-time startup. */
  document.addEventListener("DOMContentLoaded", async () => {
    bindLogin();
    bindNav();

    const live = await API.probe();
    const badge = $("#server-status");
    if (live) { badge.textContent = "Backend: Java server connected"; badge.classList.add("live"); }
    else {
      badge.textContent = "Backend: Java server NOT reachable — start it with run-server.bat";
      badge.classList.add("local");
    }
  });

  /* Sign-in: resolves the staff id against the Java server's registry. */
  function bindLogin() {
    const doLogin = async (staffId) => {
      staffId = (staffId || "").trim();
      const err = $("#login-error");
      let s = null;
      try {
        const staff = await API.getStaff();
        s = staff.find(x => x.staffId.toLowerCase() === staffId.toLowerCase()) || null;
      } catch (e) {
        err.hidden = false;
        err.textContent = e.message;
        return;
      }
      if (s == null) {
        err.hidden = false;
        err.textContent = "Unknown staff ID. Try S-001, S-002 or S-003, or create a new account.";
        return;
      }
      state.staff = s;
      state.role = ROLE_STAFF[s.role];
      err.hidden = true;
      $("#login-screen").hidden = true;
      $("#app").hidden = false;
      $("#user-badge").textContent = staffShort(s);
      renderRoleUi();
      loadLiveStaff(); // refresh the server staff cache for name display
      go("dashboard");
    };

    $("#login-btn").addEventListener("click", () => doLogin($("#login-id").value));
    $("#login-id").addEventListener("keydown", (e) => { if (e.key === "Enter") doLogin($("#login-id").value); });
    $$(".chip").forEach(c => c.addEventListener("click", () => doLogin(c.dataset.staff)));
    $("#logout-btn").addEventListener("click", () => {
      state.staff = null;
      $("#app").hidden = true;
      $("#login-screen").hidden = false;
      $("#login-id").value = "";
    });
    bindSignup();
  }

  /* Sign-up screen: full name + role -> server/local creates the account
   * with a generated S-XXX id -> success screen with a "back to sign-in"
   * button. Three screens share one show() switch. */
  function bindSignup() {
    const show = (screen) => {
      $("#login-screen").hidden = screen !== "login";
      $("#signup-screen").hidden = screen !== "signup";
      $("#signup-success").hidden = screen !== "success";
    };

    $("#goto-signup").addEventListener("click", () => {
      $("#signup-error").hidden = true;
      $("#signup-name").value = "";
      $("#signup-role").value = "";
      show("signup");
    });
    $("#signup-back").addEventListener("click", () => show("login"));

    const submit = async () => {
      const err = $("#signup-error");
      const fullName = $("#signup-name").value.trim();
      const role = $("#signup-role").value;

      if (!fullName || fullName.length < 2) {
        err.hidden = false;
        err.textContent = "Please enter your full name (at least 2 characters).";
        return;
      }
      if (!role) {
        err.hidden = false;
        err.textContent = "Please select a role: doctor, nurse or billing.";
        return;
      }

      try {
        const staff = await API.signup(fullName, role);
        // Cache the new account so staffLabel() resolves its name later.
        liveStaffRecords[staff.staffId] = staff;
        $("#new-staff-id").textContent = staff.staffId;
        $("#new-staff-detail").textContent = staffName(staff) + " · account created successfully.";
        show("success");
        toast("Staff account created: " + staff.staffId, "success");
      } catch (e) {
        err.hidden = false;
        err.textContent = e.message || "Sign-up failed.";
      }
    };

    $("#signup-btn").addEventListener("click", submit);
    $("#signup-name").addEventListener("keydown", (e) => { if (e.key === "Enter") submit(); });
    $("#signup-role").addEventListener("keydown", (e) => { if (e.key === "Enter") submit(); });
    $("#success-back").addEventListener("click", () => {
      show("login");
      $("#login-id").value = "";
      $("#login-id").focus();
    });
  }

  /* ===================== SECTION 4: NAVIGATION =========================
   * The top-bar buttons call go(view), which highlights the active button
   * and calls the matching view function below. renderRoleUi() applies
   * role-based visibility (e.g. billing officers don't see AI Care Plan).
   * ==================================================================== */
  function bindNav() {
    $$(".nav-btn").forEach(btn => btn.addEventListener("click", () => go(btn.dataset.view)));
  }

  function renderRoleUi() {
    // Billing officers cannot prescribe or generate AI plans — mirror backend rules.
    $("#nav-ai").hidden = !state.role.canGenerateAiPlan;
  }

  function go(view) {
    state.view = view;
    $$(".nav-btn").forEach(b => b.classList.toggle("active", b.dataset.view === view));
    const views = {
      dashboard: viewDashboard,
      patients: viewPatients,
      prescribe: viewPrescribe,
      inventory: viewInventory,
      "ai-plan": viewAiPlan,
      staff: viewStaff,
      audit: viewAudit,
    };
    views[view]();
  }

  /* ===================== SECTION 5: VIEWS ==============================
   * One async function per screen. Each writes #main's HTML, then binds
   * its events. Data always arrives via the API object (engine.js).
   * ==================================================================== */

  /* ---------- View: Dashboard ----------
   * Four stat cards (formulary / low stock / out of stock / pending
   * prescriptions) + the recent security events card with shortcut
   * buttons. The pending list refreshes from the server in live mode. */
  async function viewDashboard() {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Dashboard</h2>
      <p>Welcome back, ${esc(staffShort(state.staff))}.</p></div>
      <div id="dash-body"><p class="muted">Loading…</p></div>`;

    const body = $("#dash-body");
    try {
      // The server sends plain medication records — filter with field checks
      // (the low-stock rule was already applied by the Java engine when it
      // sent stock + reorderLevel on each record).
      const meds = await API.getInventory();
      const low = meds.filter(m => m.stock > 0 && m.stock <= m.reorderLevel);
      const out = meds.filter(m => m.stock === 0);
      const logs = await API.getAudit();
      const recent = logs.slice(-6).reverse();

      const canRx = state.role.canWritePrescription;

      body.innerHTML = `
        <div class="grid grid-4">
          <div class="card stat-card">
            <div class="stat-icon tone-blue">💊</div>
            <div><h3>${meds.length}</h3><p>Medications in formulary</p></div>
          </div>
          <div class="card stat-card">
            <div class="stat-icon tone-amber">📉</div>
            <div><h3>${low.length}</h3><p>Low-stock items</p></div>
          </div>
          <div class="card stat-card">
            <div class="stat-icon tone-red">⛔</div>
            <div><h3>${out.length}</h3><p>Out of stock</p></div>
          </div>
          <div class="card pending-card" id="pending-card">
            <div class="stat-card">
              <div class="stat-icon tone-blue">📋</div>
              <div><h3 id="pending-count">${pendingList().length}</h3><p>Pending prescriptions</p></div>
            </div>
            <div id="pending-list">${renderPendingList()}</div>
          </div>
        </div>
        <div class="card">
          <h3>Recent security events</h3>
          <p class="muted small">Zero-trust audit ledger — every chart view is logged.</p>
          ${recent.length ? `<div class="table-wrap"><table class="data">
            <thead><tr><th>Log</th><th>Staff</th><th>Action</th><th>Result</th></tr></thead>
            <tbody>${recent.map(e => `
              <tr>
                <td class="mono">${esc(e.logId)}</td>
                <td>${esc(staffLabel(e.staffId))}</td>
                <td class="audit-action">${esc(e.action)}</td>
                <td>${e.accessGranted ? '<span class="tag green">ALLOWED</span>' : '<span class="tag red">BLOCKED</span>'}</td>
              </tr>`).join("")}
            </tbody></table></div>` : `<p class="empty-note">No audit events yet.</p>`}
          <div class="actions-row">
            <button class="btn primary small" data-goto="prescribe" ${canRx ? "" : "hidden"}>New prescription</button>
            <button class="btn small" data-goto="patients">Patient charts</button>
            <button class="btn small" data-goto="inventory">Inventory</button>
          </div>
        </div>`;
      $$("[data-goto]", body).forEach(b => b.addEventListener("click", () => go(b.dataset.goto)));
      await loadLivePendingRx();
      bindPendingCard();
    } catch (err) {
      body.innerHTML = "";
      showError(body, err);
    }
  }

  /* ---------- Dashboard: pending prescriptions card ----------
   * Served by the Java server; livePendingRx caches the current list. */
  let livePendingRx = [];

  function pendingList() {
    return livePendingRx.filter(r => r.status === "PENDING");
  }

  async function loadLivePendingRx() {
    try {
      livePendingRx = await API.getPendingRx();
    } catch (e) { /* dashboard shows what it has */ }
  }

  function renderPendingList() {
    const list = pendingList();
    if (list.length === 0) {
      return "";
    }
    return list.map(rx => `
      <div class="pending-item">
        <div class="pending-info">
          <strong>${esc(rx.medicationName)}</strong> ×${rx.quantity}
          <span class="muted small">for ${esc(rx.patientName)} (${esc(rx.patientId)})</span>
        </div>
        <button class="btn small" data-collect="${esc(rx.rxId)}">Mark collected</button>
      </div>`).join("");
  }

  function bindPendingCard() {
    const card = $("#pending-card");
    if (!card) return;
    const counter = $("#pending-count");
    if (counter) counter.textContent = pendingList().length;
    $$("[data-collect]", card).forEach(b => b.addEventListener("click", async () => {
      try {
        await API.collectRx(b.dataset.collect);
        toast(`Prescription ${b.dataset.collect} marked collected`, "success");
        await loadLivePendingRx();
        const list = $("#pending-list");
        if (list) list.innerHTML = renderPendingList();
        bindPendingCard();
      } catch (err) {
        showError($("#pending-card"), err);
      }
    }));
  }

  /* ---------- View: Patients ----------
   * Table of all patients (redacted to the role), "＋ Add patient" form
   * with a success screen, and the per-patient chart with allergy scan. */
  async function viewPatients() {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Patients</h2>
      <p>Chart sections are redacted to your role. Click a row to open the chart.</p></div>
      <div class="card" id="patients-card"><p class="muted">Loading…</p></div>`;

    const card = $("#patients-card");
    try {
      const staffId = state.staff.staffId;

      // The server returns the role-redacted list (and records the audit
      // entries server-side, exactly like the Java zero-trust design).
      const views = await API.getPatients(staffId);

      card.innerHTML = `
        <div class="actions-row" style="margin-top:0;">
          <button class="btn primary small" id="add-patient-btn">＋ Add patient</button>
        </div>
        <div class="spacer"></div>
        <div class="table-wrap"><table class="data">
          <thead><tr><th>Patient ID</th><th>Name</th><th>Age</th><th>Clearance</th><th></th></tr></thead>
          <tbody>
            ${views.map(v => `
              <tr class="clickable" data-pid="${esc(v.patientId)}">
                <td class="mono">${esc(v.patientId)}</td>
                <td>${isRedacted(v.fullName)
                  ? '<span class="redacted-text">REDACTED</span>'
                  : esc(v.fullName)}</td>
                <td>${isRedacted(v.fullName) || v.age === 0 ? '<span class="muted">—</span>' : esc(v.age)}</td>
                <td>${isRedacted(v.fullName)
                  ? '<span class="tag red">NO ACCESS</span>'
                  : (state.role.sections.includes("GENERAL_CLINICAL")
                      ? '<span class="tag green">CLINICAL VIEW</span>'
                      : '<span class="tag amber">DEMOGRAPHICS ONLY</span>')}</td>
                <td class="muted small">View chart →</td>
              </tr>`).join("")}
          </tbody>
        </table></div>`;

      $("#add-patient-btn").addEventListener("click", openAddPatient);
      $$("tr[data-pid]", card).forEach(tr =>
        tr.addEventListener("click", () => openChart(tr.dataset.pid)));
    } catch (err) {
      card.innerHTML = "";
      showError(card, err);
    }
  }

  /* ---------- Patients: add-patient form + success screen ----------
   * Collects name/age/weight/diagnosis/allergies/psych notes; the
   * backend generates the P-XXX id and returns it for the success card. */
  function openAddPatient() {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Add patient</h2>
      <p>New patients receive the next available ID automatically (P-XXX format).</p></div>
      <div class="card">
        <div class="form-grid">
          <div>
            <label class="form-label" for="np-name">Full name</label>
            <input id="np-name" type="text" placeholder="e.g. Sarah Tan">
          </div>
          <div class="form-row">
            <div>
              <label class="form-label" for="np-age">Age (years)</label>
              <input id="np-age" type="number" min="0" max="120" placeholder="e.g. 35">
            </div>
            <div>
              <label class="form-label" for="np-weight">Weight (kg)</label>
              <input id="np-weight" type="number" min="1" max="300" step="0.1" placeholder="e.g. 65.5">
            </div>
          </div>
          <div>
            <label class="form-label" for="np-dx">General diagnosis</label>
            <input id="np-dx" type="text" placeholder="e.g. fever, infection">
          </div>
          <div>
            <label class="form-label" for="np-allergies">Allergies</label>
            <input id="np-allergies" type="text" placeholder="e.g. penicillin; aspirin (separate with ; or ,)">
            <div class="form-hint">Leave empty if the patient has no known allergies.</div>
          </div>
          <div>
            <label class="form-label" for="np-notes">Psychiatric notes</label>
            <textarea id="np-notes" placeholder="e.g. No psychiatric history recorded."></textarea>
          </div>
          <button class="btn primary" id="np-submit">Add patient</button>
          <div id="np-error"></div>
        </div>
      </div>`;
    $("#np-submit").addEventListener("click", submitAddPatient);
    $("#np-name").addEventListener("keydown", (e) => { if (e.key === "Enter") submitAddPatient(); });
  }

  async function submitAddPatient() {
    const err = $("#np-error");
    err.innerHTML = "";
    try {
      const p = await API.addPatient(
        $("#np-name").value,
        $("#np-age").value,
        $("#np-weight").value,
        $("#np-dx").value,
        $("#np-allergies").value,
        $("#np-notes").value);
      // Success screen with generated ID + redirect to patient list.
      const main = $("#main");
      main.innerHTML = `<div class="page-head"><h2>Patient added</h2></div>
        <div class="card success-card" style="max-width:520px;margin:0 auto;">
          <div class="success-icon">✅</div>
          <h3>Patient details successfully added</h3>
          <div class="staff-id-box">
            <span class="muted small">Generated patient ID</span>
            <strong id="new-patient-id" class="mono">${esc(p.patientId)}</strong>
          </div>
          <p class="muted small">${esc(p.fullName)} is now in the patient registry.</p>
          <button class="btn primary wide" id="np-done">View patient list</button>
        </div>`;
      $("#np-done").addEventListener("click", () => go("patients"));
      toast("Patient added: " + p.patientId, "success");
    } catch (e) {
      showError(err, e);
    }
  }

  async function openChart(pid) {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Patient chart</h2>
      <p>Zero-trust view for ${esc(staffName(state.staff))}.</p></div>
      <div class="grid grid-wide">
        <div class="card" id="chart-card"><p class="muted">Loading…</p></div>
        <div class="card" id="scan-card"><p class="muted">Allergy scan runs when clinical data is visible.</p></div>
      </div>`;

    const chartCard = $("#chart-card");
    try {
      const v = await API.getPatient(state.staff.staffId, pid);
      if (v == null) {
        chartCard.innerHTML = `<div class="alert error">Patient not found: ${esc(pid)}</div>`;
        return;
      }
      const demoOk = !isRedacted(v.fullName);
      const clinOk = v.generalDiagnosis !== REDACTED;
      const psyOk = v.psychiatricNotes !== REDACTED;

      const field = (label, value, visible) => `
        <div class="chart-row"><dt>${label}</dt><dd>${
          visible ? esc(value) : '<span class="redacted-text">' + esc(REDACTED) + "</span>"
        }</dd></div>`;

      chartCard.innerHTML = `
        <h3>${demoOk ? esc(v.fullName) : "Restricted chart"} <span class="muted mono small">${esc(v.patientId)}</span></h3>
        <div class="chart-rows">
          ${field("Full name", v.fullName, demoOk)}
          ${field("Age", v.age, demoOk && v.age > 0)}
          ${field("Weight", (v.weightKg > 0 ? v.weightKg + " kg" : "—"), clinOk && v.weightKg > 0)}
          ${field("General diagnosis", v.generalDiagnosis, clinOk)}
          ${field("Allergies", v.allergies.filter(a => a !== REDACTED).join(", ") || "None recorded", clinOk)}
          ${field("Psychiatric notes", v.psychiatricNotes, psyOk)}
        </div>`;

      // Allergy scan across the whole formulary (only meaningful with clinical
      // clearance). The scan itself runs in the Java engine (server-side).
      const scanCard = $("#scan-card");
      if (clinOk) {
        const allergies = v.allergies.filter(a => a !== REDACTED).join("; ");
        scanCard.innerHTML = `<h3>Allergy scan — full formulary</h3>
          <p class="muted small">Allergens on file: ${esc(allergies || "none")}</p>
          <p class="muted small">Scanning…</p>`;
        try {
          const warnings = await API.allergyScan(state.staff.staffId, pid);
          scanCard.innerHTML = `<h3>Allergy scan — full formulary</h3>
            <p class="muted small">Allergens on file: ${esc(allergies || "none")}</p>
            ${warnings.map(w => `<div class="alert warn mono">${esc(w)}</div>`).join("")
              || '<div class="alert ok">No conflicts found in the formulary.</div>'}`;
        } catch (scanErr) {
          scanCard.innerHTML = `<h3>Allergy scan — full formulary</h3>
            <p class="muted small">Allergens on file: ${esc(allergies || "none")}</p>
            <div class="alert error">${esc(scanErr.message)}</div>`;
        }
      } else {
        scanCard.innerHTML = `<h3>Allergy scan</h3>
          <div class="alert warn">Allergy data requires general-clinical clearance — redacted for your role.</div>`;
      }

      const actions = document.createElement("div");
      actions.className = "actions-row";
      if (state.role.canWritePrescription) {
        const b = document.createElement("button");
        b.className = "btn primary small";
        b.textContent = "Prescribe for this patient";
        b.addEventListener("click", () => { go("prescribe"); setTimeout(() => { const sel = $("#rx-patient"); if (sel) sel.value = pid; onRxPatientChange(); }, 0); });
        actions.appendChild(b);
      }
      const back = document.createElement("button");
      back.className = "btn ghost small";
      back.textContent = "← Back to patient list";
      back.addEventListener("click", () => go("patients"));
      actions.appendChild(back);
      chartCard.appendChild(actions);
    } catch (err) {
      chartCard.innerHTML = "";
      showError(chartCard, err);
    }
  }

  /* ---------- View: Prescribe ----------
   * Dispense form (patient, medication, quantity, diagnosis) + a live
   * "Safety check" panel that shows the allergy scan, dosing instruction
   * and stock BEFORE anything is dispensed. Doctors only — other roles
   * get a blocked message instead. */
  async function viewPrescribe() {
    const main = $("#main");
    if (!state.role.canWritePrescription) {
      main.innerHTML = `<div class="page-head"><h2>Prescribe</h2></div>
        <div class="card"><div class="alert error">Only an attending doctor can write prescriptions.
        Your account has prescription access blocked.</div></div>`;
      return;
    }
    main.innerHTML = `<div class="page-head"><h2>Write prescription</h2>
      <p>Allergy and stock checks run before anything is dispensed.</p></div>
      <div class="grid grid-wide">
        <div class="card">
          <div class="form-grid" id="rx-form">
            <div>
              <label class="form-label" for="rx-patient">Patient</label>
              <select id="rx-patient"></select>
            </div>
            <div class="form-row">
              <div>
                <label class="form-label" for="rx-med">Medication</label>
                <select id="rx-med"></select>
              </div>
              <div>
                <label class="form-label" for="rx-qty">Quantity (units)</label>
                <input id="rx-qty" type="number" min="1" value="1">
              </div>
            </div>
            <div>
              <label class="form-label">Diagnosis (drives AI suggestions)</label>
              <input id="rx-diagnosis" type="text" placeholder="e.g. fever, infection">
              <div class="form-hint">Auto-filled from the patient chart when available.</div>
            </div>
            <button class="btn primary" id="rx-submit">Dispense &amp; record</button>
          </div>
          <div id="rx-result"></div>
        </div>
        <div class="card" id="rx-check">
          <h3>Safety check</h3>
          <p class="muted small">Pick a patient and medication — the allergy scan and dosing
          instruction appear here before you dispense.</p>
        </div>
      </div>`;

    const patSel = $("#rx-patient");
    // Patient options come from the server's registry (role-redacted names).
    try {
      const staffId = state.staff.staffId;
      const list = await API.getPatients(staffId);
      for (const v of list) {
        const o = document.createElement("option");
        o.value = v.patientId;
        o.textContent = v.patientId + " — " + (v.redacted ? "[REDACTED]" : v.fullName);
        patSel.appendChild(o);
      }
    } catch (e) {
      const result = $("#rx-result");
      if (result) showError(result, e);
    }
    patSel.addEventListener("change", () => { onRxPatientChange(); loadRxPatientView(); });

    // Fetch the selected patient's redacted chart for the safety-check panel.
    async function loadRxPatientView() {
      const id = patSel.value;
      if (!id) return;
      try {
        const v = await API.getPatient(state.staff.staffId, id);
        if (v) {
          rxPatientViews[id] = {
            patientId: v.patientId, fullName: v.fullName, age: v.age, weightKg: v.weightKg,
            generalDiagnosis: v.generalDiagnosis, psychiatricNotes: v.psychiatricNotes,
            allergies: (v.allergies || []).filter(a => a !== REDACTED),
          };
          renderRxCheck();
        }
      } catch (e) { /* safety check shows what it has */ }
    }
    if (patSel.value) loadRxPatientView();

    await refreshRxMeds();
    $("#rx-med").addEventListener("change", renderRxCheck);
    $("#rx-qty").addEventListener("input", renderRxCheck);
    $("#rx-diagnosis").addEventListener("input", () => {});

    $("#rx-submit").addEventListener("click", submitRx);
    onRxPatientChange();
  }

  /** Refills the medication dropdown from the server's inventory. */
  async function refreshRxMeds() {
    const medSel = $("#rx-med");
    if (!medSel) return;
    medSel.innerHTML = "";
    const meds = await API.getInventory();
    for (const m of meds) {
      const o = document.createElement("option");
      o.value = m.id;
      o.textContent = m.id + " — " + m.name;
      medSel.appendChild(o);
    }
  }

  function currentRxPatient() {
    const id = ($("#rx-patient") || {}).value;
    // The server-side redacted chart (name/age/weight/allergies).
    return rxPatientViews[id] || null;
  }

  // Cache of redacted charts fetched from the server for the safety-check panel.
  const rxPatientViews = {};

  function onRxPatientChange() {
    const p = currentRxPatient();
    const dx = $("#rx-diagnosis");
    if (p && dx && dx.value === "" && p.generalDiagnosis && !isRedacted(p.generalDiagnosis)) {
      dx.value = p.generalDiagnosis.toLowerCase();
    }
    renderRxCheck();
  }

  function renderRxCheck() {
    const box = $("#rx-check");
    if (!box) return;
    const p = currentRxPatient();
    const medId = ($("#rx-med") || {}).value;
    if (!p || !medId) return;

    // The DOSE and the CONFLICT verdict are computed by the Java engine —
    // fetch them server-side and only display them here.
    box.innerHTML = `
      <h3>Safety check</h3>
      <div class="chart-rows">
        <div class="chart-row"><dt>Patient</dt><dd>${esc(p.fullName)} · ${p.age} yrs · ${esc(TextUtil.fmt(p.weightKg))} kg</dd></div>
        <div class="chart-row"><dt>Allergies</dt><dd>${esc(p.allergies.join("; ") || "none recorded")}</dd></div>
      </div>
      <p class="muted small">Checking dose and conflicts on the server…</p>`;
    loadRxSafety(p, medId);
  }

  /** Server-side safety verdict for the current patient + medication. */
  async function loadRxSafety(p, medId) {
    const box = $("#rx-check");
    if (!box) return;
    try {
      const [dose, inv] = await Promise.all([
        API.doseCheck(state.staff.staffId, p.patientId, medId),
        API.getInventory(),
      ]);
      const med = inv.find(m => m.id === medId) || { name: medId, type: "?", stock: 0, reorderLevel: 0 };
      box.innerHTML = `
        <h3>Safety check</h3>
        <div class="chart-rows">
          <div class="chart-row"><dt>Patient</dt><dd>${esc(p.fullName)} · ${p.age} yrs · ${esc(TextUtil.fmt(p.weightKg))} kg</dd></div>
          <div class="chart-row"><dt>Allergies</dt><dd>${esc(p.allergies.join("; ") || "none recorded")}</dd></div>
          <div class="chart-row"><dt>Selected drug</dt><dd>${esc(med.name)} ${typeTag(med.type)} ${stockTag(med)}</dd></div>
          <div class="chart-row"><dt>Dose</dt><dd>${esc(dose.dose)}</dd></div>
          <div class="chart-row"><dt>Administration</dt><dd>${esc(dose.administration)}</dd></div>
        </div>
        ${dose.valid
          ? '<div class="alert ok">Dose verified by the server. Dispensing re-runs the allergy scan.</div>'
          : `<div class="alert warn">${esc(dose.dose)}</div>`}`;
    } catch (e) {
      // Allergy conflicts arrive here as PharmacyError kind "AllergyConflict".
      box.innerHTML = `
        <h3>Safety check</h3>
        <div class="alert ${e.kind === "AllergyConflict" || e.kind === "Forbidden" ? "error" : "warn"}">${esc(e.message)}</div>`;
    }
  }

  async function submitRx() {
    const result = $("#rx-result");
    result.innerHTML = "";
    const patientId = $("#rx-patient").value;
    const medicationId = $("#rx-med").value;
    const quantity = parseInt($("#rx-qty").value, 10);

    if (!patientId || !medicationId || !Number.isInteger(quantity) || quantity < 1) {
      result.innerHTML = `<div class="alert error">Pick a patient, a medication and a quantity of at least 1.</div>`;
      return;
    }

    try {
      const m = await API.prescribe(state.staff.staffId, patientId, medicationId, quantity);
      toast(`Prescribed ${m.name} x${quantity} to ${patientId}`, "success");
      result.innerHTML = `<div class="alert ok">Dispensed ${esc(m.name)} — quantity ${quantity}.
        Recorded in the audit log as PRESCRIBE by ${esc(state.staff.staffId)}.</div>`;
      await refreshRxMeds();
      renderRxCheck();
    } catch (err) {
      if (err.kind === "AllergyConflict") toast("Blocked: allergy conflict", "error");
      else if (err.kind === "InsufficientStock") toast("Blocked: insufficient stock", "warn");
      showError(result, err);
      await refreshRxMeds();
      renderRxCheck();
    }
  }

  /* ---------- View: Inventory ----------
   * Formulary table (type tags, indication tags, stock badges, price) with
   * a Restock panel and a polymorphic Dose calculator per medication. */
  async function viewInventory() {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Inventory</h2>
      <p>Formulary, stock levels and dosing calculators.</p></div>
      <div class="card" id="inv-card"><p class="muted">Loading…</p></div>`;

    const card = $("#inv-card");
    try {
      const meds = await API.getInventory(); // plain records from the server

      card.innerHTML = `
        <div class="table-wrap"><table class="data">
          <thead><tr>
            <th>ID</th><th>Name</th><th>Type</th><th>Ingredient</th>
            <th>Indications</th><th>Stock</th><th>Price</th><th>Actions</th>
          </tr></thead>
          <tbody>
            ${meds.map(m => `
              <tr data-mid="${esc(m.id)}">
                <td class="mono">${esc(m.id)}</td>
                <td><strong>${esc(m.name)}</strong></td>
                <td>${typeTag(m.type)}</td>
                <td>${esc(m.ingredient)}</td>
                <td>${String(m.indications).split(/[;,]/).map(i => i.trim()).filter(i => i !== "")
                  .map(i => `<span class="tag">${esc(i)}</span>`).join("")}</td>
                <td>${stockTag(m)}</td>
                <td class="mono">${esc(fmtMoney(m.unitPrice))}</td>
                <td>
                  <button class="btn small" data-restock="${esc(m.id)}">Restock</button>
                  <button class="btn ghost small" data-dose="${esc(m.id)}">Dose calc</button>
                </td>
              </tr>`).join("")}
          </tbody>
        </table></div>
        <div id="inv-panel"></div>`;

      $$("[data-restock]", card).forEach(b => b.addEventListener("click", (e) => {
        e.stopPropagation();
        openRestockPanel(b.dataset.restock);
      }));
      $$("[data-dose]", card).forEach(b => b.addEventListener("click", (e) => {
        e.stopPropagation();
        openDosePanel(b.dataset.dose);
      }));
    } catch (err) {
      card.innerHTML = "";
      showError(card, err);
    }
  }

  async function openRestockPanel(medId) {
    const panel = $("#inv-panel");
    // Look the medication up in the server's inventory.
    let m = null;
    try {
      const meds = await API.getInventory();
      m = meds.find(x => x.id === medId);
    } catch (e) { showError(panel, e); return; }
    if (!m) return;
    panel.innerHTML = `
      <div class="spacer"></div>
      <h3>Restock — ${esc(m.name)}</h3>
      <p class="muted small">Current stock ${m.stock}, reorder level ${m.reorderLevel}.</p>
      <div class="form-grid">
        <div class="form-row">
          <div>
            <label class="form-label" for="rs-qty">Quantity to add</label>
            <input id="rs-qty" type="number" min="1" value="${Math.max(m.reorderLevel * 2 - m.stock, 1)}">
          </div>
          <div style="align-self:end;">
            <button class="btn primary" id="rs-go">Add stock</button>
            <button class="btn ghost" id="rs-cancel">Cancel</button>
          </div>
        </div>
      </div>`;

    $("#rs-cancel").addEventListener("click", () => { panel.innerHTML = ""; });
    $("#rs-go").addEventListener("click", async () => {
      const qty = parseInt($("#rs-qty").value, 10);
      try {
        await API.restock(medId, qty);
        toast(`Restocked ${m.name} +${qty}`, "success");
        await viewInventory();
        openRestockPanel(medId);
      } catch (err) {
        showError(panel, err);
      }
    });
  }

  async function openDosePanel(medId) {
    const panel = $("#inv-panel");
    // Look the medication up in the server's inventory (for the label text).
    let m = null;
    try {
      const meds = await API.getInventory();
      m = meds.find(x => x.id === medId);
    } catch (e) { showError(panel, e); return; }
    if (!m) return;
    panel.innerHTML = `
      <div class="spacer"></div>
      <h3>Dose calculator — ${esc(m.name)}</h3>
      <p class="muted small">Polymorphic dosing: ${m.type === "TABLET"
        ? "fixed strength, child 50% / elderly 75%"
        : m.type === "LIQUID" ? "mg per kg converted to ml" : "mg per kg capped at a maximum"}</p>
      <div class="form-grid">
        <div class="form-row">
          <div>
            <label class="form-label" for="dc-weight">Patient weight (kg)</label>
            <input id="dc-weight" type="number" min="1" max="300" value="70">
          </div>
          <div>
            <label class="form-label" for="dc-age">Patient age (years)</label>
            <input id="dc-age" type="number" min="0" max="120" value="30">
          </div>
        </div>
        <div id="dc-out"></div>
      </div>`;

    // The dose is computed by the Java engine on every input change.
    const calc = async () => {
      const w = $("#dc-weight").value;
      const a = $("#dc-age").value;
      const out = $("#dc-out");
      out.innerHTML = `<p class="muted small">Calculating on the server…</p>`;
      try {
        const res = await API.doseCalculator(state.staff.staffId, medId, w, a);
        out.innerHTML = res.valid
          ? `<div class="alert ok mono">${esc(res.dose)}</div>`
          : `<div class="alert error">${esc(res.dose)}</div>`;
      } catch (e) {
        out.innerHTML = `<div class="alert error">${esc(e.message)}</div>`;
      }
    };
    $("#dc-weight").addEventListener("input", calc);
    $("#dc-age").addEventListener("input", calc);
    calc();
  }

  /* ---------- View: AI Care Plan ----------
   * Picks a patient + diagnosis and generates the role-specific plan
   * (doctor / nurse / front-desk text) with a copy button. The plan is
   * generated by the engine (or the server) and logged as
   * AI_CARE_PLAN_GENERATED / AI_CARE_PLAN_DENIED in the audit trail. */
  async function viewAiPlan() {
    const main = $("#main");
    if (!state.role.canGenerateAiPlan) {
      main.innerHTML = `<div class="page-head"><h2>AI Care Plan</h2></div>
        <div class="card"><div class="alert error">Your account is not authorised
        to generate AI care plans. The attempt would be logged as
        AI_CARE_PLAN_DENIED.</div></div>`;
      return;
    }

    main.innerHTML = `<div class="page-head"><h2>AI Care Plan</h2>
      <p>Role-specific suggestion generated from the live inventory, allergy scan and dosing rules.
      A licensed clinician must review before use.</p></div>
      <div class="card">
        <div class="form-grid">
          <div>
            <label class="form-label" for="ai-patient">Patient</label>
            <select id="ai-patient"></select>
          </div>
          <div>
            <label class="form-label" for="ai-diagnosis">Diagnosis / symptoms</label>
            <input id="ai-diagnosis" type="text" placeholder="e.g. infection, fever" value="infection, fever">
            <div class="form-hint">Separate terms with commas — each is matched against the formulary.</div>
          </div>
          <button class="btn primary" id="ai-go">Generate plan</button>
        </div>
        <div id="ai-result"></div>
      </div>`;

    const sel = $("#ai-patient");
    // Patient options come from the server's registry (role-redacted names).
    try {
      const list = await API.getPatients(state.staff.staffId);
      for (const v of list) {
        const o = document.createElement("option");
        o.value = v.patientId;
        o.textContent = v.patientId + " — " + (v.redacted ? "[REDACTED]" : v.fullName);
        sel.appendChild(o);
      }
    } catch (e) {
      const box = $("#ai-result");
      if (box) showError(box, e);
    }
    sel.addEventListener("change", async () => {
      // Auto-fill the diagnosis from the patient's chart (clinical roles only).
      try {
        const v = await API.getPatient(state.staff.staffId, sel.value);
        if (v && v.generalDiagnosis && !isRedacted(v.generalDiagnosis)) {
          $("#ai-diagnosis").value = v.generalDiagnosis.toLowerCase();
        }
      } catch (e2) { /* keep the current diagnosis text */ }
    });
    sel.dispatchEvent(new Event("change"));

    $("#ai-go").addEventListener("click", generateAiPlan);
  }

  async function generateAiPlan() {
    const box = $("#ai-result");
    box.innerHTML = `<p class="muted">Generating…</p>`;
    const patientId = $("#ai-patient").value;
    const diagnosis = $("#ai-diagnosis").value.trim();
    try {
      const plan = await API.aiPlan(state.staff.staffId, patientId, diagnosis);
      state.lastAiPlan = plan;
      box.innerHTML = `
        <div class="spacer"></div>
        <div class="ai-output">${esc(plan.text)}</div>
        <div class="ai-copy-row">
          <button class="btn small" id="ai-copy">Copy plan</button>
        </div>`;
      $("#ai-copy").addEventListener("click", () => {
        navigator.clipboard.writeText(plan.text)
          .then(() => toast("Plan copied to clipboard", "success"))
          .catch(() => toast("Clipboard unavailable", "warn"));
      });
      toast("AI care plan generated and logged", "success");
    } catch (err) {
      box.innerHTML = "";
      showError(box, err);
      if (err.kind === "Forbidden") toast("AI plan denied for your role", "error");
    }
  }

  /* ---------- View: Staff accounts ----------
   * Lists all accounts; attending doctors can delete any account but
   * their own (own row shows a "Signed in" tag). Nurses/billing get a
   * read-only list. */
  async function viewStaff() {
    const main = $("#main");
    // Only attending doctors manage accounts; others get read-only visibility.
    const canManage = state.role.canWritePrescription;

    main.innerHTML = `<div class="page-head"><h2>Staff accounts</h2>
      <p>${canManage
        ? "Create accounts at sign-up and delete accounts you no longer need. You cannot delete the account you are signed in with."
        : "Read-only list of registered accounts. Only attending doctors can delete accounts."}</p></div>
      <div class="card" id="staff-card"><p class="muted">Loading…</p></div>`;

    const card = $("#staff-card");
    try {
      const staff = await API.getStaff();
      // Keep the name cache fresh so staffLabel() resolves every row.
      for (const s of staff) liveStaffRecords[s.staffId] = s;

      card.innerHTML = `
        <div class="table-wrap"><table class="data">
          <thead><tr>
            <th>Staff ID</th><th>Name</th><th>Role</th><th>Actions</th>
          </tr></thead>
          <tbody>
            ${staff.map(s => `
              <tr data-sid="${esc(s.staffId)}" class="${s.staffId === state.staff.staffId ? "current-staff" : ""}">
                <td class="mono">${esc(s.staffId)}</td>
                <td>${esc(staffLabel(s.staffId))}</td>
                <td>${roleName(s.role)}</td>
                <td>${renderStaffActions(s, canManage)}</td>
              </tr>`).join("")}
          </tbody>
        </table></div>
        <div id="staff-result"></div>`;

      bindStaffDeletes(card);
    } catch (err) {
      card.innerHTML = "";
      showError(card, err);
    }
  }

  function roleName(role) {
    return { ATTENDING_DOCTOR: "Doctor", TRIAGE_NURSE: "Nurse", BILLING_OFFICER: "Billing" }[role] || role;
  }

  function renderStaffActions(s, canManage) {
    if (!canManage) return '<span class="muted small">—</span>';
    if (s.staffId === state.staff.staffId) {
      return '<span class="tag blue">Signed in</span>';
    }
    return `<button class="btn danger small" data-delete-staff="${esc(s.staffId)}">Delete</button>`;
  }

  function bindStaffDeletes(card) {
    $$("[data-delete-staff]", card).forEach(b =>
      b.addEventListener("click", async () => {
        const sid = b.dataset.deleteStaff;
        if (!confirm(`Delete staff account ${sid} (${staffLabel(sid)})? This cannot be undone.`)) return;
        try {
          await API.deleteStaff(sid, state.staff.staffId);
          toast(`Staff account ${sid} deleted`, "success");
          await viewStaff();
        } catch (err) {
          const box = $("#staff-result");
          if (box) { box.innerHTML = ""; showError(box, err); }
        }
      }));
  }

  /* ---------- View: Audit Log ----------
   * The zero-trust ledger: every chart view, prescription and AI
   * authorisation, newest first, with ALLOWED/BLOCKED badges. */
  async function viewAudit() {
    const main = $("#main");
    main.innerHTML = `<div class="page-head"><h2>Audit Log</h2>
      <p>Append-only zero-trust ledger — chart views, prescriptions and AI authorisations.</p></div>
      <div class="card" id="audit-card"><p class="muted">Loading…</p></div>`;

    const card = $("#audit-card");
    try {
      const logs = (await API.getAudit()).slice().reverse();
      card.innerHTML = `
        <div class="table-wrap"><table class="data">
          <thead><tr>
            <th>Log ID</th><th>Staff</th><th>Action</th><th>Patient</th><th>Result</th>
          </tr></thead>
          <tbody>
            ${logs.length ? logs.map(e => `
              <tr>
                <td class="mono">${esc(e.logId)}</td>
                <td>${esc(staffLabel(e.staffId))}</td>
                <td class="audit-action">${esc(e.action)}</td>
                <td class="mono">${esc(e.patientId)}</td>
                <td>${e.accessGranted
                  ? '<span class="tag green">ALLOWED</span>'
                  : '<span class="tag red">BLOCKED</span>'}</td>
              </tr>`).join("") : `<tr><td colspan="5" class="empty-note">No audit entries yet.</td></tr>`}
          </tbody>
        </table></div>`;
    } catch (err) {
      card.innerHTML = "";
      showError(card, err);
    }
  }
})();
