/* ============================================================================
 * VaultServer.java — the HTTP backend for the MediCare Rx web frontend
 * ============================================================================
 * WHAT THIS FILE IS
 *   A single-file web server, built with the JDK's built-in
 *   com.sun.net.httpserver.HttpServer (zero external libraries). It exposes a
 *   REST API under /api/ and serves the static frontend files from web/, so
 *   one process runs the entire application (no CORS setup needed because
 *   the API and the pages share the same origin).
 *
 *   It does NOT re-implement any business rules. Every request is handled by
 *   the existing engine classes:
 *     - src/security/VaultRepository  -> zero-trust redaction + audit ledger
 *     - src/pharmacy/MedicationInventory -> stock, allergy scan, prescribing
 *     - src/pharmacy/AISuggestionFactory -> role-specific AI care plans
 *
 * HOW TO RUN
 *   From the project root:   java -cp bin VaultServer [port]
 *   Or just double-click:    run-server.bat        (compiles + runs + opens browser)
 *   Default port: 8000. Open http://localhost:8000.
 *
 * WHY THE DEFAULT PACKAGE?
 *   The pharmacy classes (Medication, MedicationInventory, …) declare no
 *   package — like Backend2Test. Java cannot import default-package classes
 *   from a named package, so this server also lives in the default package.
 *   src/model and src/security DO declare packages and are imported normally.
 *
 * MAP OF THIS FILE
 *   1. Imports & class fields ............ shared state (vault, inventory, …)
 *   2. Constructor ...................... loads (or seeds) all persistent data
 *   3. main() ........................... entry point: starts the HTTP server
 *   4. Routing .......................... maps URL + method -> handler method
 *   5. Static file serving .............. sends web/ files with correct MIME
 *   6. Endpoint handlers ................ one method per API operation
 *   7. Helpers .......................... persistence, ID generation, rebuild
 *   8. Request/response plumbing ........ read JSON, send JSON, errors
 *
 * API CONTRACT (engine.js on the frontend probes /api/health and calls these)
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
 * PERSISTENCE (data/ folder, created on first run)
 *   data/staff.json ....... all staff accounts          (JsonStore JSON)
 *   data/patients.json .... all patient charts          (JsonStore JSON)
 *   data/pending_rx.json .. pending prescriptions       (JsonStore JSON)
 *   data/inventory.txt .... medication stock levels     (MedicationInventory's
 *                            own save/load format, seeded from
 *                            src/pharmacy/medications.txt on first run)
 *   The audit log is in-memory only (same as the Java class' design) — it
 *   resets on restart and fills up again as requests arrive.
 *
 * ERROR MAPPING (frontend shows these messages directly)
 *   InvalidInputException .......... 400 {kind:"InvalidInput"}
 *   MedicationNotFoundException .... 404 {kind:"MedicationNotFound"}
 *   AllergyConflictException ....... 409 {kind:"AllergyConflict"}
 *   InsufficientStockException ..... 409 {kind:"InsufficientStock"}
 *   ForbiddenException (internal) .. 403 {kind:"Forbidden"}
 *   anything else .................. 500 {kind:"Error"}
 * ==========================================================================*/

/* --- imports: HTTP server plumbing, I/O, file paths, collections --- */
import com.sun.net.httpserver.HttpExchange;        // one request/response pair
import com.sun.net.httpserver.HttpServer;          // the tiny JDK HTTP server

import java.io.IOException;                        // declared by file/IO calls
import java.io.InputStream;                        // read request bodies
import java.io.OutputStream;                       // write response bodies
import java.io.PrintWriter;                        // stack traces for the log
import java.io.StringWriter;                       // stack traces for the log
import java.net.InetSocketAddress;                 // the port to listen on
import java.nio.charset.StandardCharsets;          // UTF-8 everywhere
import java.nio.file.Files;                        // file checks/reads
import java.nio.file.Path;                         // file paths
import java.nio.file.Paths;                        // build paths from strings
import java.util.ArrayList;                        // list building
import java.util.HashMap;                          // empty request body map
import java.util.LinkedHashMap;                    // JSON objects keep key order
import java.util.List;                             // lists
import java.util.Map;                              // JSON objects are Maps

/* --- imports: the existing business-logic engine (NOT modified) --- */
import model.Patient;                              // patient chart record
import model.StaffAccount;                         // abstract staff account
import security.AttendingDoctor;                   // doctor role (full access)
import security.BillingOfficer;                    // billing role (demographics only)
import security.Sections;                          // redaction marker constant
import security.TriageNurse;                       // nurse role (no psych notes)
import security.VaultRepository;                   // zero-trust vault + audit log
// (Medication, MedicationInventory, AISuggestionFactory, the custom exceptions
//  come from the default package — see the note above.)

public class VaultServer {

    /* ======================================================================
     * 1. CLASS FIELDS — the server's in-memory state
     * ==================================================================== */

    /** Zero-trust repository: staff, patients and the audit ledger. */
    private VaultRepository vault; // not final: rebuilt in removeStaff()

    /** The medication formulary + live stock levels (loaded from disk). */
    private final MedicationInventory inventory;

    /** Pending prescriptions keyed by rxId ("RX-1", "RX-2", …). */
    private final Map<String, Map<String, Object>> pendingRx = new LinkedHashMap<>();

    /** Keeps RX ids increasing across restarts (never reuses an id). */
    private int rxCounter = 0;

    /** Folder holding the static frontend (…/web). */
    private final Path webRoot;

    /** Folder holding the JSON persistence files (…/data). */
    private final Path dataDir;

    /* ======================================================================
     * 2. CONSTRUCTOR — load everything from disk (or seed demo data)
     * ==================================================================== */

    public VaultServer(Path webRoot, Path dataDir) throws IOException, InvalidInputException {
        this.webRoot = webRoot;   // where index.html etc. live
        this.dataDir = dataDir;   // where the JSON databases live
        this.vault = new VaultRepository(); // empty vault, filled below

        /* ---- staff accounts: data/staff.json, or seed demo accounts ---- */
        Map<String, Object> staffStore = JsonStore.load(dataDir.resolve("staff.json"));
        List<Map<String, Object>> staffList = asList(staffStore == null ? null : staffStore.get("staff"));
        if (staffList == null) {
            // First run (no file): create the three demo accounts.
            vault.addStaff(new AttendingDoctor("S-001", "Dr. Chen", "Cardiology"));
            vault.addStaff(new TriageNurse("S-002", "Nurse Shira", "Emergency"));
            vault.addStaff(new BillingOfficer("S-003", "Okafor", "Finance"));
        } else {
            // Later runs: rebuild each StaffAccount from its stored JSON record.
            for (Map<String, Object> s : staffList) addStaffTo(vault, s);
        }

        /* ---- patients: data/patients.json, or seed demo patients ---- */
        Map<String, Object> patientStore = JsonStore.load(dataDir.resolve("patients.json"));
        List<Map<String, Object>> patientList = asList(patientStore == null ? null : patientStore.get("patients"));
        if (patientList == null) {
            // First run: the four demo patients (mirrors Backend1Test seed data).
            Patient p1 = new Patient("P-101", "Adam Idris", 40, 62.5,
                "Community-acquired pneumonia", "Reports anxiety episodes; on CBT referral.");
            p1.addAllergy("Penicillin");
            Patient p2 = new Patient("P-102", "Nur Qaisara", 54, 84.0,
                "Unstable angina", "History of depression; sertraline 50mg.");
            p2.addAllergy("Aspirin");
            Patient p3 = new Patient("P-103", "Maya Karin", 27, 58.0,
                "Ankle fracture", "No psychiatric history recorded.");
            Patient p4 = new Patient("P-104", "David Lee", 66, 77.3,
                "Type 2 diabetes, hypertension", "Mild cognitive decline under observation.");
            p4.addAllergy("Penicillin");
            p4.addAllergy("Aspirin");
            vault.addPatient(p1); vault.addPatient(p2); vault.addPatient(p3); vault.addPatient(p4);
        } else {
            // Later runs: rebuild each Patient (with allergies) from JSON.
            for (Map<String, Object> p : patientList) addPatientFromRecord(p);
        }

        /* ---- pending prescriptions: data/pending_rx.json ---- */
        Map<String, Object> rxStore = JsonStore.load(dataDir.resolve("pending_rx.json"));
        List<Map<String, Object>> rxList = asList(rxStore == null ? null : rxStore.get("pending"));
        if (rxList != null) {
            for (Map<String, Object> r : rxList) {
                pendingRx.put(String.valueOf(r.get("rxId")), r); // restore entry
                try { rxCounter = Math.max(rxCounter, Integer.parseInt(String.valueOf(r.get("num")))); }
                catch (Exception e) { /* record without num — keep going */ }
            }
        }

        /* ---- inventory: persisted stock, else the pharmacy seed file ---- */
        this.inventory = new MedicationInventory();
        Path persistedInventory = dataDir.resolve("inventory.txt");
        if (Files.isRegularFile(persistedInventory)) {
            inventory.load(persistedInventory.toString()); // stock levels survive restarts
        } else {
            inventory.load("src/pharmacy/medications.txt"); // first run: seed formulary
        }
    }

    /* ======================================================================
     * 3. ENTRY POINT — start the HTTP server
     * ==================================================================== */

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8000; // optional port argument
        Path root = Paths.get("").toAbsolutePath();                    // project root = working dir
        Path webRoot = Files.isDirectory(root.resolve("web")) ? root.resolve("web") : root; // find web/
        Path dataDir = root.resolve("data");                           // persistence folder
        Files.createDirectories(dataDir);                              // create data/ if missing

        VaultServer server = new VaultServer(webRoot, dataDir);        // load state
        HttpServer http = HttpServer.create(new InetSocketAddress(port), 0); // bind to port

        http.createContext("/api/", server::handleApi);   // REST API routes
        http.createContext("/", server::handleStatic);    // everything else: files
        http.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(8)); // 8 worker threads
        http.start();                                      // begin listening

        System.out.println("VaultServer running on http://localhost:" + port);
        System.out.println("Web root:  " + webRoot);
        System.out.println("Data dir:  " + dataDir);
        System.out.println("Press Ctrl+C to stop.");
    }

    /* ======================================================================
     * 4. ROUTING — one place that maps "METHOD + path" to a handler
     *    Every handler throws the business exceptions it may produce; the
     *    catch-chain at the bottom converts each into a JSON error response
     *    with the right HTTP status code (see the error map at the top).
     * ==================================================================== */

    private void handleApi(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();   // e.g. "/api/patients/P-101"
        String method = ex.getRequestMethod();        // "GET", "POST", "DELETE"
        try {
            // Health probe: the frontend calls this to detect the server.
            if (path.equals("/api/health")) {
                sendJson(ex, 200, Map.of("status", "ok"));

            // Staff: list / sign-up / delete.
            } else if (path.equals("/api/staff") && method.equals("GET")) {
                handleGetStaff(ex);
            } else if (path.equals("/api/staff/signup") && method.equals("POST")) {
                handleSignup(ex);
            } else if (path.startsWith("/api/staff/") && method.equals("DELETE")) {
                handleDeleteStaff(ex, path.substring("/api/staff/".length())); // id from URL

            // Patients: role-redacted list / add / single chart.
            } else if (path.equals("/api/patients") && method.equals("GET")) {
                handleGetPatients(ex);
            } else if (path.equals("/api/patients") && method.equals("POST")) {
                handleAddPatient(ex);
            } else if (path.startsWith("/api/patients/") && method.equals("GET")) {
                handleGetPatient(ex, path.substring("/api/patients/".length())); // id from URL

            // Prescribing: dispense / pending list / collect.
            } else if (path.equals("/api/prescribe") && method.equals("POST")) {
                handlePrescribe(ex);

            // Inventory: formulary / restock.
            } else if (path.equals("/api/inventory") && method.equals("GET")) {
                handleGetInventory(ex);
            } else if (path.equals("/api/inventory/restock") && method.equals("POST")) {
                handleRestock(ex);
            } else if (path.equals("/api/prescriptions") && method.equals("GET")) {
                // Inline handler: return only PENDING prescriptions.
                List<Map<String, Object>> out = new ArrayList<>();
                for (Map<String, Object> rx : pendingRx.values()) {
                    if ("PENDING".equals(rx.get("status"))) out.add(rx);
                }
                sendJson(ex, 200, out);
            } else if (path.equals("/api/prescriptions/collect") && method.equals("POST")) {
                handleCollectRx(ex);

            // AI care plans + the audit log.
            } else if (path.equals("/api/ai-plan") && method.equals("POST")) {
                handleAiPlan(ex);
            } else if (path.equals("/api/audit") && method.equals("GET")) {
                handleGetAudit(ex);

            } else {
                sendError(ex, 404, "Unknown endpoint: " + method + " " + path, "NotFound");
            }

        /* ---- error mapping: business exception -> HTTP status + JSON body.
         * The frontend reads body.error (message) and body.kind (error class). */
        } catch (InvalidInputException e) {          // bad input from the user
            sendError(ex, 400, e.getMessage(), "InvalidInput");
        } catch (MedicationNotFoundException e) {    // unknown medication/patient id
            sendError(ex, 404, e.getMessage(), "MedicationNotFound");
        } catch (AllergyConflictException e) {       // allergy conflict blocked it
            sendError(ex, 409, e.getMessage(), "AllergyConflict");
        } catch (InsufficientStockException e) {     // not enough stock
            sendError(ex, 409, e.getMessage(), "InsufficientStock");
        } catch (ForbiddenException e) {             // role not permitted
            sendError(ex, 403, e.getMessage(), "Forbidden");
        } catch (Exception e) {                      // unexpected bug: log + 500
            StringWriter sw = new StringWriter();
            e.printStackTrace(new PrintWriter(sw));
            System.err.println("Error on " + method + " " + path + "\n" + sw);
            sendError(ex, 500, "Internal server error: " + e.getMessage(), "Error");
        }
    }

    /* ======================================================================
     * 5. STATIC FILES — serve web/ (index.html, *.js, *.css, …)
     *    Serving the frontend from the same origin as the API means the
     *    browser needs no CORS configuration at all.
     * ==================================================================== */

    private void handleStatic(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if (path.equals("/")) path = "/index.html";            // "/" -> the app page
        Path file = webRoot.resolve(path.substring(1)).normalize(); // strip leading '/'
        // Security: the resolved path must stay inside web/ (blocks ../ attacks),
        // and it must be a real file.
        if (!file.startsWith(webRoot) || !Files.isRegularFile(file)) {
            sendBytes(ex, 404, "text/plain; charset=utf-8", "Not found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        // Pick the Content-Type from the file extension (default: raw bytes).
        String mime = "application/octet-stream";
        String name = file.getFileName().toString().toLowerCase();
        if (name.endsWith(".html") || name.endsWith(".htm")) mime = "text/html; charset=utf-8";
        else if (name.endsWith(".js")) mime = "text/javascript; charset=utf-8";
        else if (name.endsWith(".css")) mime = "text/css; charset=utf-8";
        else if (name.endsWith(".json")) mime = "application/json";
        else if (name.endsWith(".png")) mime = "image/png";
        else if (name.endsWith(".svg")) mime = "image/svg+xml";
        else if (name.endsWith(".ico")) mime = "image/x-icon";
        sendBytes(ex, 200, mime, Files.readAllBytes(file)); // send the file bytes
    }

    /* ======================================================================
     * 6. ENDPOINT HANDLERS — one method per API operation
     * ==================================================================== */

    /** GET /api/staff — list every staff account as JSON. */
    private void handleGetStaff(HttpExchange ex) throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < vault.getStaffCount(); i++) {   // walk the staff array
            StaffAccount s = vault.getStaffAt(i);
            Map<String, Object> m = new LinkedHashMap<>();  // one JSON object
            m.put("staffId", s.getStaffId());               // e.g. "S-001"
            m.put("name", s.getName());                     // e.g. "Dr. Chen"
            m.put("department", s.getDepartment());         // e.g. "Cardiology"
            m.put("role", s.getRoleName());                 // e.g. "ATTENDING_DOCTOR"
            out.add(m);
        }
        sendJson(ex, 200, out); // -> [{"staffId":...}, ...]
    }

    /** POST /api/staff/signup — create a new account with the next free S-XXX id. */
    private void handleSignup(HttpExchange ex) throws IOException, InvalidInputException {
        Map<String, Object> body = readBody(ex);                    // parse the JSON body
        String fullName = str(body.get("fullName"));                // required
        String role = str(body.get("role")).trim().toLowerCase();   // "doctor"|"nurse"|"billing"
        if (fullName == null || fullName.trim().length() < 2) {     // validate name
            throw new InvalidInputException("Full name must be at least 2 characters.");
        }
        StaffAccount account; // build the right role subclass (polymorphism)
        switch (role) {
            case "doctor": account = new AttendingDoctor(nextStaffId(), fullName.trim(), "General"); break;
            case "nurse": account = new TriageNurse(nextStaffId(), fullName.trim(), "General"); break;
            case "billing": account = new BillingOfficer(nextStaffId(), fullName.trim(), "Finance"); break;
            default: throw new InvalidInputException("Role must be doctor, nurse or billing.");
        }
        // addStaff returns false when the 30-account limit is reached.
        if (!vault.addStaff(account)) throw new InvalidInputException("Staff registry is full (30 accounts).");
        saveStaff(); // persist to data/staff.json
        Map<String, Object> out = new LinkedHashMap<>();  // respond with the new account
        out.put("staffId", account.getStaffId());         // the generated id (e.g. "S-004")
        out.put("name", account.getName());
        out.put("department", account.getDepartment());
        out.put("role", account.getRoleName());
        sendJson(ex, 201, out); // 201 = created
    }

    /** DELETE /api/staff/{id} — delete an account (with guard rails). */
    private void handleDeleteStaff(HttpExchange ex, String id) throws IOException, InvalidInputException {
        Map<String, Object> body = readBody(ex);                 // {actingStaffId: "..."}
        String acting = str(body.get("actingStaffId"));          // who is deleting
        StaffAccount target = vault.findStaffById(id);            // look up the target
        if (target == null) throw new InvalidInputException("Staff account not found: " + id);
        if (vault.getStaffCount() <= 1) {                         // never delete the last account
            throw new InvalidInputException("Cannot delete the last remaining staff account.");
        }
        if (acting != null && !acting.isBlank() && target.getStaffId().equalsIgnoreCase(acting.trim())) {
            throw new InvalidInputException("You cannot delete the account you are signed in with. Sign out first.");
        }
        removeStaff(target.getStaffId()); // rebuilds vault + persists (see helper)
        sendJson(ex, 200, Map.of("deleted", target.getStaffId()));
    }

    /** GET /api/patients?staffId=X — the patient list, REDACTED to the caller's role. */
    private void handleGetPatients(HttpExchange ex) throws IOException {
        String staffId = queryParam(ex, "staffId");               // who is asking
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < vault.getPatientCount(); i++) {       // walk all patients
            Patient p = vault.getPatientAt(i);
            // getRedactedPatientView does the zero-trust work: hides fields the
            // role may not see AND writes VIEW_CHART / ACCESS_DENIED_* audit entries.
            Patient r = vault.getRedactedPatientView(staffId, p.getPatientId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("patientId", r.getPatientId());                 // always visible
            m.put("fullName", r.getFullName());                   // or [REDACTED…]
            m.put("age", r.getAge());                             // or 0 when hidden
            m.put("redacted", Sections.REDACTED.equals(r.getFullName())); // quick flag for the UI
            out.add(m);
        }
        sendJson(ex, 200, out);
    }

    /** POST /api/patients — add a patient; the server generates the P-XXX id. */
    private void handleAddPatient(HttpExchange ex) throws IOException, InvalidInputException {
        Map<String, Object> body = readBody(ex);           // the form fields
        String fullName = str(body.get("fullName"));       // required
        String diagnosis = str(body.get("generalDiagnosis")); // required
        if (fullName == null || fullName.trim().length() < 2) {
            throw new InvalidInputException("Full name must be at least 2 characters.");
        }
        if (diagnosis == null || diagnosis.isBlank()) {
            throw new InvalidInputException("General diagnosis cannot be empty.");
        }
        int age;                                           // parse + range-check age
        double weight;
        try {
            age = Integer.parseInt(str(body.get("age")).trim());
        } catch (Exception e) { throw new InvalidInputException("Age must be a whole number between 0 and 120."); }
        try {
            weight = Double.parseDouble(str(body.get("weightKg")).trim());
        } catch (Exception e) { throw new InvalidInputException("Weight must be between 1 and 300 kg."); }
        if (age < 0 || age > 120) throw new InvalidInputException("Age must be a whole number between 0 and 120.");
        if (weight < 1 || weight > 300) throw new InvalidInputException("Weight must be between 1 and 300 kg.");

        // Psychiatric notes are optional — default to the standard phrase.
        String notes = str(body.get("psychiatricNotes"));
        if (notes == null || notes.isBlank()) notes = "No psychiatric history recorded.";

        // Allergies arrive as one string like "penicillin; aspirin" — split on ; or ,
        // and add each term (Patient.addAllergy de-duplicates itself).
        String allergies = str(body.get("allergies"));
        Patient p = new Patient(nextPatientId(), fullName.trim(), age, weight, diagnosis.trim(), notes.trim());
        if (allergies != null && !allergies.isBlank()) {
            for (String a : allergies.split("[;,]")) {
                if (!a.isBlank()) p.addAllergy(a.trim());
            }
        }
        // addPatient returns false at the 100-record cap.
        if (!vault.addPatient(p)) throw new InvalidInputException("Patient registry is full (100 records).");
        savePatients(); // persist to data/patients.json
        Map<String, Object> out = new LinkedHashMap<>();  // the success screen needs these
        out.put("patientId", p.getPatientId());           // e.g. "P-005"
        out.put("fullName", p.getFullName());
        sendJson(ex, 201, out);
    }

    /** GET /api/patients/{id}?staffId=X — one chart, redacted to the caller's role. */
    private void handleGetPatient(HttpExchange ex, String id) throws IOException {
        String staffId = queryParam(ex, "staffId");        // who is asking
        Patient r = vault.getRedactedPatientView(staffId, id); // zero-trust view + audit
        if (r == null) { sendError(ex, 404, "Patient not found: " + id, "NotFound"); return; }
        Map<String, Object> m = new LinkedHashMap<>();     // chart fields (some may be
        m.put("patientId", r.getPatientId());              //  [REDACTED…] strings)
        m.put("fullName", r.getFullName());
        m.put("age", r.getAge());                          // 0 when hidden
        m.put("weightKg", r.getWeightKg());                // 0.0 when hidden
        m.put("generalDiagnosis", r.getGeneralDiagnosis());
        m.put("psychiatricNotes", r.getPsychiatricNotes());
        List<String> allergies = new ArrayList<>();        // ["[REDACTED…]"] when hidden
        for (int i = 0; i < r.getAllergyCount(); i++) allergies.add(r.getAllergies()[i]);
        m.put("allergies", allergies);
        sendJson(ex, 200, m);
    }

    /** POST /api/prescribe — the main dispensing flow.
     *  Permission check -> patient lookup -> allergy scan -> stock deduction
     *  -> audit entry -> pending prescription. Each failure throws its own
     *  exception, which the router converts into the matching HTTP error. */
    private void handlePrescribe(HttpExchange ex) throws IOException, InvalidInputException,
            MedicationNotFoundException, AllergyConflictException, InsufficientStockException, ForbiddenException {
        Map<String, Object> body = readBody(ex);           // who/what/how much
        String staffId = str(body.get("staffId"));         // prescribing staff
        String patientId = str(body.get("patientId"));     // target patient
        String medicationId = str(body.get("medicationId")); // target drug
        int quantity;
        try { quantity = Integer.parseInt(str(body.get("quantity")).trim()); }
        catch (Exception e) { throw new InvalidInputException("Quantity must be a positive whole number."); }
        if (quantity < 1) throw new InvalidInputException("Quantity must be a positive whole number.");

        // 1) Permission: only attending doctors may prescribe.
        StaffAccount s = vault.findStaffById(staffId);
        if (s == null || !s.canWritePrescription()) {
            if (s != null) vault.recordAudit(s, patientId, "PRESCRIBE_DENIED", false); // log the attempt
            throw new ForbiddenException("Only an attending doctor can write a prescription.");
        }
        // 2) Patient must exist.
        Patient p = vault.findPatientById(patientId);
        if (p == null) {
            vault.recordAudit(s, patientId, "PRESCRIBE_NOT_FOUND", false);
            throw new MedicationNotFoundException(patientId);
        }
        // 3) Allergies as "a; b; c" — the format AllergyScanner expects.
        StringBuilder allergies = new StringBuilder();
        for (int i = 0; i < p.getAllergyCount(); i++) {
            if (i > 0) allergies.append("; ");
            allergies.append(p.getAllergies()[i]);
        }
        // 4) The engine call: allergy scan FIRST, then stock deduction.
        //    Throws AllergyConflictException / InsufficientStockException /
        //    MedicationNotFoundException as needed.
        Medication m = inventory.prescribe(medicationId, allergies.toString(), quantity);
        vault.recordAudit(s, patientId, "PRESCRIBE", true); // allowed -> logged
        saveInventory(); // persist the new stock level

        // 5) Record the pending prescription (shown on the dashboard until collected).
        rxCounter++;                                       // never reuse ids
        Map<String, Object> rx = new LinkedHashMap<>();
        rx.put("rxId", "RX-" + rxCounter);                 // e.g. "RX-4"
        rx.put("num", rxCounter);                          // numeric copy for restore
        rx.put("patientId", p.getPatientId());
        rx.put("patientName", p.getFullName());
        rx.put("medicationId", m.getId());
        rx.put("medicationName", m.getName());
        rx.put("quantity", quantity);
        rx.put("dose", m.getDosingInstruction(p.getWeightKg(), p.getAge())); // polymorphic dosing
        rx.put("status", "PENDING");                       // until collected
        pendingRx.put((String) rx.get("rxId"), rx);
        savePendingRx(); // persist to data/pending_rx.json

        // Respond with the dispensed medication + the new rx id.
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("medication", medToJson(m));
        out.put("rxId", rx.get("rxId"));
        sendJson(ex, 200, out);
    }

    /** GET /api/inventory — the whole formulary with live stock. */
    private void handleGetInventory(HttpExchange ex) throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Medication m : inventory.toArray()) out.add(medToJson(m)); // each as JSON
        sendJson(ex, 200, out);
    }

    /** POST /api/inventory/restock — add stock to one medication. */
    private void handleRestock(HttpExchange ex) throws IOException, InvalidInputException,
            MedicationNotFoundException {
        Map<String, Object> body = readBody(ex);              // {medicationId, quantity}
        String medicationId = str(body.get("medicationId"));
        int quantity;
        try { quantity = Integer.parseInt(str(body.get("quantity")).trim()); }
        catch (Exception e) { throw new InvalidInputException("Restock quantity must be a positive whole number."); }
        inventory.restock(medicationId, quantity);            // engine validates + adds
        saveInventory();                                      // persist stock
        sendJson(ex, 200, Map.of("restocked", medicationId, "quantity", quantity));
    }

    /** POST /api/prescriptions/collect — mark a pending prescription collected. */
    private void handleCollectRx(HttpExchange ex) throws IOException, InvalidInputException {
        Map<String, Object> body = readBody(ex);              // {rxId: "RX-4"}
        String rxId = str(body.get("rxId"));
        Map<String, Object> rx = pendingRx.get(rxId);         // find the entry
        if (rx == null || !"PENDING".equals(rx.get("status"))) {
            throw new InvalidInputException("Pending prescription not found: " + rxId);
        }
        rx.put("status", "COLLECTED");                        // flip the status
        savePendingRx();                                      // persist
        sendJson(ex, 200, Map.of("collected", rxId));
    }

    /** POST /api/ai-plan — generate a role-specific AI care plan.
     *  Zero-trust: authorizeAiPlan() checks the role and logs the attempt
     *  (AI_CARE_PLAN_GENERATED / AI_CARE_PLAN_DENIED) before anything runs. */
    private void handleAiPlan(HttpExchange ex) throws IOException, InvalidInputException,
            MedicationNotFoundException, ForbiddenException {
        Map<String, Object> body = readBody(ex);               // {staffId, patientId, diagnosis}
        String staffId = str(body.get("staffId"));
        String patientId = str(body.get("patientId"));
        String diagnosis = str(body.get("diagnosis"));         // free-text symptoms
        if (diagnosis == null || diagnosis.isBlank()) {
            throw new InvalidInputException("Diagnosis / symptoms cannot be empty.");
        }

        StaffAccount s = vault.findStaffById(staffId);         // requesting staff
        Patient p = vault.findPatientById(patientId);          // target patient
        if (s == null || p == null) throw new MedicationNotFoundException(patientId);
        boolean allowed = vault.authorizeAiPlan(staffId, patientId); // role check + audit entry
        if (!allowed) {
            if (s != null && !s.canGenerateAiPlan()) {         // billing officers
                throw new ForbiddenException("Billing officers are not authorised to generate AI care plans.");
            }
            throw new ForbiddenException("AI care plan request denied for this staff role.");
        }

        // Allergies again as "a; b; c" for the AI engine.
        StringBuilder allergies = new StringBuilder();
        for (int i = 0; i < p.getAllergyCount(); i++) {
            if (i > 0) allergies.append("; ");
            allergies.append(p.getAllergies()[i]);
        }
        // Map the staff role to the AI-suggestion subclass the factory expects.
        String role = s.getRoleName().equals("ATTENDING_DOCTOR") ? "DOCTOR"
            : s.getRoleName().equals("TRIAGE_NURSE") ? "NURSE" : "FRONTDESK";
        // The factory returns Doctor/Nurse/FrontDesk plan (polymorphism) and
        // generate() builds the full text using the live inventory.
        AISuggestion sug = AISuggestionFactory.create(role, p.getPatientId(), p.getFullName(),
            p.getAge(), p.getWeightKg(), allergies.toString(), diagnosis);
        String text = sug.generate(inventory);

        // Return everything the frontend displays (header info + the text).
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("role", sug.getRole());
        out.put("title", sug.getTitle());
        out.put("patientId", sug.getPatientId());
        out.put("patientName", sug.getPatientName());
        out.put("age", sug.getAge());
        out.put("weightKg", sug.getWeightKg());
        out.put("allergies", sug.getAllergies());
        out.put("diagnosis", sug.getDiagnosis());
        out.put("timestamp", sug.getTimestamp());
        out.put("text", text); // the multi-line plan itself
        sendJson(ex, 200, out);
    }

    /** GET /api/audit — the security log (most recent entries of this run). */
    private void handleGetAudit(HttpExchange ex) throws IOException {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < vault.getLogCount(); i++) {   // walk the log array
            model.AuditEntry e = vault.getSecurityLog()[i];
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("logId", e.getLogId());                 // "LOG-12"
            m.put("staffId", e.getStaffId());             // "S-001" or "UNKNOWN"
            m.put("staffRole", e.getStaffRole());         // e.g. "ATTENDING_DOCTOR"
            m.put("patientId", e.getPatientId());         // "P-102" or "-"
            m.put("action", e.getAction());               // e.g. "VIEW_CHART"
            m.put("accessGranted", e.isAccessGranted());  // ALLOWED vs BLOCKED
            out.add(m);
        }
        sendJson(ex, 200, out);
    }

    /* ======================================================================
     * 7. HELPERS — persistence, ID generation, conversions
     * ==================================================================== */

    /** Internal 403 signal (the engine's exceptions have no "forbidden" type). */
    private static final class ForbiddenException extends Exception {
        ForbiddenException(String message) { super(message); }
    }

    /** Converts a Medication into the JSON map the frontend expects.
     *  Shared columns come from the getters; the two type-specific columns
     *  (strength/mg-per-kg/etc.) are parsed back out of toFileLine() because
     *  the pharmacy subclasses don't expose them as getters. */
    private Map<String, Object> medToJson(Medication m) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("id", m.getId());                  // "M001"
        o.put("name", m.getName());              // "Paracetamol 500mg"
        o.put("ingredient", m.getIngredient());  // active ingredient
        o.put("allergenTags", m.getAllergenTags()); // "penicillin;beta-lactam"
        o.put("indications", m.getIndications());   // "fever;pain;headache"
        o.put("stock", m.getStock());            // current units
        o.put("unitPrice", m.getUnitPrice());    // RM per unit
        o.put("reorderLevel", m.getReorderLevel());
        o.put("dosesPerDay", m.getDosesPerDay());
        o.put("type", m.getType());              // TABLET | LIQUID | INJECTABLE
        // The file line ends with the two type-specific numbers — reuse them.
        // TABLET:   strengthMg | tabletsPerDose
        // LIQUID:   mgPerKg    | concentrationMgPerMl
        // INJECTABLE: mgPerKg  | maxDoseMg
        String[] cols = m.toFileLine().split("\\|", -1);
        if (cols.length == 12) {                 // 12 columns = intact line
            try {
                switch (m.getType()) {
                    case "TABLET" -> { o.put("strengthMg", Double.parseDouble(cols[10])); o.put("tabletsPerDose", Integer.parseInt(cols[11])); }
                    case "LIQUID" -> { o.put("mgPerKg", Double.parseDouble(cols[10])); o.put("concentrationMgPerMl", Double.parseDouble(cols[11])); }
                    case "INJECTABLE" -> { o.put("mgPerKg", Double.parseDouble(cols[10])); o.put("maxDoseMg", Double.parseDouble(cols[11])); }
                }
            } catch (NumberFormatException e) { /* leave extras out on parse issues */ }
        }
        return o;
    }

    /** Next free staff id in the S-XXX format (skips gaps left by deletions). */
    private String nextStaffId() {
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (int i = 0; i < vault.getStaffCount(); i++) taken.add(vault.getStaffAt(i).getStaffId().toUpperCase());
        int n = vault.getStaffCount() + 1;              // start after the current count
        while (taken.contains(String.format("S-%03d", n))) n++; // skip taken ids
        return String.format("S-%03d", n);              // e.g. "S-004"
    }

    /** Next free patient id in the P-XXX format (same skipping logic). */
    private String nextPatientId() {
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (int i = 0; i < vault.getPatientCount(); i++) taken.add(vault.getPatientAt(i).getPatientId().toUpperCase());
        int n = vault.getPatientCount() + 1;
        while (taken.contains(String.format("P-%03d", n))) n++;
        return String.format("P-%03d", n);              // e.g. "P-005"
    }

    /** Rebuilds a Patient (with allergies) from a stored JSON record. */
    private void addPatientFromRecord(Map<String, Object> p) {
        try {
            Patient patient = new Patient(str(p.get("patientId")), str(p.get("fullName")),
                (int) num(p.get("age")), num(p.get("weightKg")),
                str(p.get("generalDiagnosis")), str(p.get("psychiatricNotes")));
            // Allergies are stored as a simple string list — add each one.
            List<String> plainAllergies = asStringList(p.get("allergies"));
            if (plainAllergies != null) for (String a : plainAllergies) patient.addAllergy(a);
            vault.addPatient(patient);
        } catch (Exception e) { /* corrupted record: skip it rather than crash */ }
    }

    /** Deletes a staff account by REBUILDING the vault. Why not just remove
     *  the entry? VaultRepository (src/security) has no removeStaff() and those
     *  files are frozen. So: snapshot the CURRENT in-memory staff (minus the
     *  target), patients and audit log, build a fresh vault with them, swap
     *  it in, and persist the new staff list to disk. Rebuilding from the
     *  in-memory list (not from disk) is what actually removes the account —
     *  the disk file still contains it at this point. */
    private void removeStaff(String staffId) {
        List<StaffAccount> staffKeep = new ArrayList<>();  // staff minus the target
        for (int i = 0; i < vault.getStaffCount(); i++) {
            StaffAccount s = vault.getStaffAt(i);
            if (!s.getStaffId().equalsIgnoreCase(staffId)) staffKeep.add(s);
        }
        List<Patient> patientKeep = new ArrayList<>();     // snapshot patients
        for (int i = 0; i < vault.getPatientCount(); i++) patientKeep.add(vault.getPatientAt(i));
        List<model.AuditEntry> logKeep = new ArrayList<>(); // snapshot audit log
        for (int i = 0; i < vault.getLogCount(); i++) logKeep.add(vault.getSecurityLog()[i]);

        VaultRepository fresh = new VaultRepository();     // empty vault
        for (StaffAccount s : staffKeep) fresh.addStaff(s); // staff minus target
        for (Patient p : patientKeep) fresh.addPatient(p);  // patients back in

        this.vault = fresh;                                // swap the repository in

        // Re-record the audit history (recordAudit assigns fresh sequential ids).
        for (model.AuditEntry e : logKeep) {
            StaffAccount actor = fresh.findStaffById(e.getStaffId());
            fresh.recordAudit(actor, e.getPatientId(), e.getAction(), e.isAccessGranted());
        }

        saveStaff(); // persist the shortened staff list to data/staff.json
    }

    /** Reads staff.json and returns its records (empty list when unreadable). */
    private List<Map<String, Object>> staffRecordsFromDisk() {
        try {
            Map<String, Object> store = JsonStore.load(dataDir.resolve("staff.json"));
            List<Map<String, Object>> list = asList(store == null ? null : store.get("staff"));
            return list == null ? new ArrayList<>() : list;
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    /** Rebuilds one StaffAccount of the right subclass from a JSON record. */
    private void addStaffTo(VaultRepository target, Map<String, Object> rec) {
        String role = str(rec.get("role"));         // decides the subclass
        String id = str(rec.get("staffId"));
        String name = str(rec.get("name"));
        String dept = str(rec.get("department"));
        if (id == null || name == null) return;     // record incomplete — skip
        if (dept == null || dept.isBlank()) dept = "General";
        StaffAccount account = switch (role == null ? "" : role) {
            case "ATTENDING_DOCTOR" -> new AttendingDoctor(id, name, dept);
            case "TRIAGE_NURSE" -> new TriageNurse(id, name, dept);
            case "BILLING_OFFICER" -> new BillingOfficer(id, name, dept);
            default -> null;                        // unknown role — skip
        };
        if (account != null) target.addStaff(account);
    }

    /** Writes all staff accounts to data/staff.json. */
    private void saveStaff() {
        List<Map<String, Object>> staff = new ArrayList<>();
        for (int i = 0; i < vault.getStaffCount(); i++) { // flatten each account
            StaffAccount s = vault.getStaffAt(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("staffId", s.getStaffId());
            m.put("name", s.getName());
            m.put("department", s.getDepartment());
            m.put("role", s.getRoleName());
            staff.add(m);
        }
        JsonStore.save(dataDir.resolve("staff.json"), Map.of("staff", staff));
    }

    /** Writes all patient charts (with allergies) to data/patients.json. */
    private void savePatients() {
        List<Map<String, Object>> patients = new ArrayList<>();
        for (int i = 0; i < vault.getPatientCount(); i++) { // flatten each chart
            Patient p = vault.getPatientAt(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("patientId", p.getPatientId());
            m.put("fullName", p.getFullName());
            m.put("age", p.getAge());
            m.put("weightKg", p.getWeightKg());
            m.put("generalDiagnosis", p.getGeneralDiagnosis());
            m.put("psychiatricNotes", p.getPsychiatricNotes());
            List<String> allergies = new ArrayList<>();
            for (int j = 0; j < p.getAllergyCount(); j++) allergies.add(p.getAllergies()[j]);
            m.put("allergies", allergies);
            patients.add(m);
        }
        JsonStore.save(dataDir.resolve("patients.json"), Map.of("patients", patients));
    }

    /** Writes all prescriptions (pending + collected) to data/pending_rx.json. */
    private void savePendingRx() {
        JsonStore.save(dataDir.resolve("pending_rx.json"), Map.of("pending", new ArrayList<>(pendingRx.values())));
    }

    /** Writes the live inventory (with stock) to data/inventory.txt. */
    private void saveInventory() {
        try {
            inventory.save(dataDir.resolve("inventory.txt").toString()); // engine's own format
        } catch (IOException e) { System.err.println("Could not save inventory: " + e.getMessage()); }
    }

    /* ======================================================================
     * 8. REQUEST/RESPONSE PLUMBING — low-level HTTP helpers
     * ==================================================================== */

    /** Reads the request body and parses it as a JSON object ({} if empty). */
    private Map<String, Object> readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readAllBytes();             // raw body bytes
            if (bytes.length == 0) return new HashMap<>(); // empty body = {}
            return JsonStore.parse(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    /** Extracts one query parameter (?name=value) with URL-decoding. */
    private String queryParam(HttpExchange ex, String name) {
        String q = ex.getRequestURI().getQuery();        // e.g. "staffId=S-001"
        if (q == null) return null;
        for (String pair : q.split("&")) {               // each "k=v" pair
            int eq = pair.indexOf('=');
            if (eq == -1) continue;                      // no "=" in this pair
            if (pair.substring(0, eq).equals(name)) {    // matching key
                try { return java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8); }
                catch (Exception e) { return pair.substring(eq + 1); } // undecodable: raw
            }
        }
        return null;                                     // not present
    }

    /** Sends any object as a JSON response with the given status code. */
    private void sendJson(HttpExchange ex, int status, Object data) throws IOException {
        sendBytes(ex, status, "application/json; charset=utf-8",
            JsonStore.write(data).getBytes(StandardCharsets.UTF_8));
    }

    /** Sends an error envelope {error: message, kind: kind} — the shape the
     *  frontend's error handling expects. */
    private void sendError(HttpExchange ex, int status, String message, String kind) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);   // human-readable message
        body.put("kind", kind);       // error class for branching
        sendJson(ex, status, body);
    }

    /** Lowest-level sender: sets headers, status code, writes the bytes. */
    private void sendBytes(HttpExchange ex, int status, String contentType, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.sendResponseHeaders(status, body.length);     // status + length
        try (OutputStream out = ex.getResponseBody()) { out.write(body); }
    }

    /* ---- tiny conversion helpers used above ---- */

    /** Object -> String (null-safe). */
    private static String str(Object o) { return o == null ? null : String.valueOf(o); }

    /** Object -> double (numbers stay, strings are parsed, junk becomes 0). */
    private static double num(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); }
        catch (Exception e) { return 0; }
    }

    /** Object -> List of Maps, but only if that's what it really is. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asList(Object o) {
        if (o instanceof List<?> list && (list.isEmpty() || list.get(0) instanceof Map)) {
            return (List<Map<String, Object>>) list;
        }
        return null;
    }

    /** Object -> List of Strings, but only if that's what it really is. */
    private static List<String> asStringList(Object o) {
        if (o instanceof List<?> list && (list.isEmpty() || list.get(0) instanceof String)) {
            List<String> out = new ArrayList<>();
            for (Object x : list) out.add(String.valueOf(x));
            return out;
        }
        return null;
    }
}
