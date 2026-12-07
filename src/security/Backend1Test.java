
package security;

import model.AuditEntry;
import model.Patient;

public class Backend1Test {
    static int pass = 0, fail = 0;
    static void check(String name, boolean cond) {
        if (cond) { pass++; System.out.println("PASS  " + name); }
        else { fail++; System.out.println("FAIL  " + name); }
    }
    static boolean hasAllergy(Patient p, String a) {
        return ArrayUtils.indexOfIgnoreCase(p.getAllergies(), p.getAllergyCount(), a) >= 0;
    }

    public static void main(String[] args) {
        VaultRepository v = new VaultRepository();
        v.seedDemoData();
        check("4 patients seeded", v.getPatientCount() == 4);
        check("3 staff seeded", v.getStaffCount() == 3);
        check("P-101 has Penicillin", hasAllergy(v.findPatientById("P-101"), "penicillin"));
        check("P-102 has Aspirin", hasAllergy(v.findPatientById("P-102"), "Aspirin"));

        Patient d = v.getRedactedPatientView("S-001", "P-102");
        check("Doctor sees psych notes", ArrayUtils.containsIgnoreCase(d.getPsychiatricNotes(), "depression"));
        check("Doctor sees allergy", hasAllergy(d, "Aspirin"));
        check("Doctor sees weight", d.getWeightKg() == 84.0);

        Patient n = v.getRedactedPatientView("S-002", "P-102");
        check("Nurse sees diagnosis", n.getGeneralDiagnosis().equals("Unstable angina"));
        check("Nurse psych redacted", n.getPsychiatricNotes().equals(Sections.REDACTED));

        Patient b = v.getRedactedPatientView("S-003", "P-102");
        check("Billing sees name", b.getFullName().equals("Nur Qaisara"));
        check("Billing diagnosis redacted", b.getGeneralDiagnosis().equals(Sections.REDACTED));
        check("Billing allergies hidden", !hasAllergy(b, "Aspirin"));
        check("Billing weight hidden", b.getWeightKg() == 0.0);

        Patient x = v.getRedactedPatientView("S-999", "P-102");
        check("Unknown staff fully redacted", x.getFullName().equals(Sections.REDACTED));

        check("Doctor AI allowed", v.authorizeAiPlan("S-001", "P-102"));
        check("Nurse AI allowed", v.authorizeAiPlan("S-002", "P-102"));
        check("Billing AI blocked", !v.authorizeAiPlan("S-003", "P-102"));

        boolean sawAi = false, sawBlocked = false;
        for (int i = 0; i < v.getLogCount(); i++) {
            AuditEntry e = v.getSecurityLog()[i];
            if (e.getAction().equals("AI_CARE_PLAN_GENERATED")) sawAi = true;
            if (!e.isAccessGranted()) sawBlocked = true;
        }
        check("AI generation logged", sawAi);
        check("Blocked attempts logged", sawBlocked);

        System.out.println("\n--- SECURITY LOG ---");
        for (int i = 0; i < v.getLogCount(); i++) {
            AuditEntry e = v.getSecurityLog()[i];
            System.out.println(e.getLogId() + " | " + e.getStaffId() + " (" + e.getStaffRole() + ") | "
                + e.getAction() + " | Patient " + e.getPatientId() + " | "
                + (e.isAccessGranted() ? "ALLOWED" : "BLOCKED"));
        }
        System.out.println("\n" + pass + " passed, " + fail + " failed");
    }
}
