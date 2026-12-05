/** Nurse view: administration and monitoring checklist (no prescribing decisions). */
public class NurseAISuggestion extends AISuggestion {

    public NurseAISuggestion(String patientId, String patientName, int age, double weightKg,
                             String allergies, String diagnosis) throws InvalidInputException {
        super(patientId, patientName, age, weightKg, allergies, diagnosis);
    }

    @Override public String getRole() { return "NURSE"; }
    @Override public String getTitle() { return "AI Administration & Monitoring Checklist (Nurse)"; }

    @Override
    protected String buildContent(MedicationInventory inv) throws InvalidInputException {
        StringBuilder sb = new StringBuilder();
        Medication[] safe = safeCandidates(inv);

        sb.append("1) BEFORE ADMINISTERING\n");
        sb.append("  - Verify the 5 rights: patient, drug, dose, route, time.\n");
        if (getAllergies().isEmpty()) sb.append("  - No allergies recorded: confirm verbally with the patient.\n");
        else sb.append("  - Allergies on file (").append(getAllergies()).append("): re-confirm before every dose.\n");

        sb.append("\n2) SAFE MEDICATION OPTIONS (doctor must order)\n");
        if (safe.length == 0) sb.append("  - None available. Inform the doctor.\n");
        for (int i = 0; i < safe.length; i++) {
            sb.append("  - ").append(safe[i].getName()).append(": ")
              .append(safe[i].getDosingInstruction(getWeightKg(), getAge())).append("\n")
              .append("    ").append(safe[i].getAdministrationNote()).append("\n");
        }

        boolean highRisk = getAge() < 12 || getAge() >= 65;
        sb.append("\n3) MONITORING\n");
        sb.append("  - Record vital signs ").append(highRisk ? "every 2 hours" : "every 4 hours").append(".\n");
        sb.append("  - Watch for rash, swelling or breathing difficulty: stop and alert the doctor immediately.\n");
        return sb.toString();
    }
}
