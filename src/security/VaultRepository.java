
package security;

import model.AuditEntry;
import model.Patient;
import model.StaffAccount;

public class VaultRepository {
    private final Patient[] patients = new Patient[100];
    private final StaffAccount[] staff = new StaffAccount[30];
    private final AuditEntry[] logs = new AuditEntry[500];   // the "securityLog"
    private int patientCount = 0, staffCount = 0, logCount = 0;
    private int totalLogged = 0;   // keeps logIds unique even if old entries are dropped

    // storage
    public boolean addPatient(Patient p) {
        if (p == null || patientCount >= patients.length) return false;
        patients[patientCount++] = p;
        return true;
    }
    public boolean addStaff(StaffAccount s) {
        if (s == null || staffCount >= staff.length) return false;
        staff[staffCount++] = s;
        return true;
    }

    // lookups
    public StaffAccount findStaffById(String id) {
        for (int i = 0; i < staffCount; i++)
            if (ArrayUtils.equalsIgnoreCase(staff[i].getStaffId(), id)) return staff[i];
        return null;
    }
    public Patient findPatientById(String id) {
        for (int i = 0; i < patientCount; i++)
            if (ArrayUtils.equalsIgnoreCase(patients[i].getPatientId(), id)) return patients[i];
        return null;
    }

    // audit ledger (append-only) 
    public void recordAudit(StaffAccount s, String patientId, String action, boolean allowed) {
        totalLogged++;
        AuditEntry e = new AuditEntry(
            "LOG-" + totalLogged,
            s == null ? "UNKNOWN" : s.getStaffId(),
            s == null ? "UNKNOWN" : s.getRoleName(),
            patientId, action, allowed);
        if (logCount >= logs.length) {              // full: drop oldest, keep newest 500
            for (int i = 1; i < logs.length; i++) logs[i - 1] = logs[i];
            logCount = logs.length - 1;
        }
        logs[logCount++] = e;
    }

    // zero-trust chart view
    public Patient getRedactedPatientView(String staffId, String patientId) {
        StaffAccount s = findStaffById(staffId);
        Patient p = findPatientById(patientId);
        if (p == null) {
            recordAudit(s, patientId, "VIEW_CHART_NOT_FOUND", false);
            return null;
        }
        boolean demo = s != null && s.canViewSection(Sections.DEMOGRAPHICS);
        boolean clin = s != null && s.canViewSection(Sections.GENERAL_CLINICAL);
        boolean psy  = s != null && s.canViewSection(Sections.PSYCHIATRIC_NOTES);

        recordAudit(s, patientId, "VIEW_CHART", demo);
        if (!clin) recordAudit(s, patientId, "ACCESS_DENIED_" + Sections.GENERAL_CLINICAL, false);
        if (!psy)  recordAudit(s, patientId, "ACCESS_DENIED_" + Sections.PSYCHIATRIC_NOTES, false);

        // age / weight are numbers, so a denied value becomes 0 / 0.0
        Patient v = new Patient(
            p.getPatientId(),
            demo ? p.getFullName() : Sections.REDACTED,
            demo ? p.getAge() : 0,
            clin ? p.getWeightKg() : 0.0,
            clin ? p.getGeneralDiagnosis() : Sections.REDACTED,
            psy  ? p.getPsychiatricNotes() : Sections.REDACTED);
        if (clin) {
            for (int i = 0; i < p.getAllergyCount(); i++) v.addAllergy(p.getAllergies()[i]);
        } else {
            v.addAllergy(Sections.REDACTED);
        }
        return v;
    }

    // AI clearance hook (Dev 2 calls this before generating a plan)
    public boolean authorizeAiPlan(String staffId, String patientId) {
        StaffAccount s = findStaffById(staffId);
        boolean ok = s != null && s.canGenerateAiPlan() && findPatientById(patientId) != null;
        recordAudit(s, patientId, ok ? "AI_CARE_PLAN_GENERATED" : "AI_CARE_PLAN_DENIED", ok);
        return ok;
    }

    // getters for the dashboard
    public AuditEntry[] getSecurityLog() { return logs; }
    public int getLogCount() { return logCount; }
    public int getPatientCount() { return patientCount; }
    public int getStaffCount() { return staffCount; }
    public Patient getPatientAt(int i) { return (i >= 0 && i < patientCount) ? patients[i] : null; }
    public StaffAccount getStaffAt(int i) { return (i >= 0 && i < staffCount) ? staff[i] : null; }

    // demo data
    public void seedDemoData() {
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

        addPatient(p1); addPatient(p2); addPatient(p3); addPatient(p4);

        addStaff(new AttendingDoctor("S-001", "Dr. Chen", "Cardiology"));
        addStaff(new TriageNurse("S-002", "Nurse Shira", "Emergency"));
        addStaff(new BillingOfficer("S-003", "Okafor", "Finance"));
    }
}
