/** Doctor view: medication plan (with allergy blocking + dosing) and a care plan. */
public class DoctorAISuggestion extends AISuggestion {
    private static final String[][] ADVICE = {
        {"fever", "Monitor temperature every 4 hours; encourage oral fluids and rest."},
        {"pain", "Reassess pain score at each visit; avoid combining multiple painkillers."},
        {"headache", "Rest in a quiet room; review if headache is severe or lasts more than 3 days."},
        {"infection", "Complete the full antibiotic course; review if no improvement in 48-72 hours."},
        {"allergy", "Avoid known triggers; seek urgent care for swelling or breathing difficulty."},
        {"inflammation", "Take anti-inflammatory medication with food; watch for stomach upset."}
    };

    public DoctorAISuggestion(String patientId, String patientName, int age, double weightKg,
                              String allergies, String diagnosis) throws InvalidInputException {
        super(patientId, patientName, age, weightKg, allergies, diagnosis);
    }

    @Override public String getRole() { return "DOCTOR"; }
    @Override public String getTitle() { return "AI Care Plan (Doctor)"; }

    @Override
    protected String buildContent(MedicationInventory inv) throws InvalidInputException {
        StringBuilder sb = new StringBuilder();
        String[] dx = TextUtil.tokens(getDiagnosis());
        Medication[] all = inv.toArray();
        int safeCount = 0;

        sb.append("1) MEDICATION PLAN\n");
        for (int i = 0; i < all.length; i++) {
            Medication m = all[i];
            if (!matchesIndication(m, dx)) continue;
            String[] hits = AllergyScanner.scan(m, getAllergies());
            if (hits.length > 0) {
                sb.append("  - [BLOCKED] ").append(m.getName()).append(": conflicts with allergy (")
                  .append(TextUtil.join(hits)).append(")\n");
            } else if (m.getStock() == 0) {
                sb.append("  - [OUT OF STOCK] ").append(m.getName()).append("\n");
            } else {
                safeCount++;
                sb.append("  - [SAFE] ").append(m.getName()).append(" (").append(m.getType()).append("): ")
                  .append(m.getDosingInstruction(getWeightKg(), getAge())).append("\n");
            }
        }
        if (safeCount == 0) sb.append("  No safe in-stock medication matched. Consider specialist review.\n");

        sb.append("\n2) CARE PLAN\n");
        int adviceCount = 0;
        for (int i = 0; i < ADVICE.length; i++) {
            for (int j = 0; j < dx.length; j++) {
                if (TextUtil.looseMatch(dx[j], ADVICE[i][0])) {
                    sb.append("  - ").append(ADVICE[i][1]).append("\n");
                    adviceCount++;
                    break;
                }
            }
        }
        if (adviceCount == 0) sb.append("  - Supportive care; reassess if symptoms persist.\n");
        if (getAge() < 12) sb.append("  - Paediatric patient: doses reduced; confirm weight at each visit.\n");
        if (getAge() >= 65) sb.append("  - Elderly patient: doses reduced; check kidney function and other medicines.\n");
        sb.append("  - Follow-up review in 3 days if symptoms persist.\n");
        return sb.toString();
    }
}
