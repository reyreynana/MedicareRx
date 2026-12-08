
/**
 * SHARED MODEL 2 - Blueprint for every AI suggestion.
 * generate() is a template method: it adds the common header/footer and calls the
 * role-specific buildContent() that each subclass overrides.
 * (Rule-based "expert system": reads the inventory + allergy scanner. A real LLM
 * could be plugged into buildContent() later without changing the other classes.)
 */
public abstract class AISuggestion {
    private final String patientId;
    private final String patientName;
    private final int age;
    private final double weightKg;
    private final String allergies;
    private final String diagnosis;
    private String timestamp;
    private String generatedText = "";

    protected AISuggestion(String patientId, String patientName, int age, double weightKg,
                           String allergies, String diagnosis) throws InvalidInputException {
        if (TextUtil.isBlank(patientId)) throw new InvalidInputException("Patient ID cannot be empty.");
        if (TextUtil.isBlank(patientName)) throw new InvalidInputException("Patient name cannot be empty.");
        if (age < 0 || age > 120) throw new InvalidInputException("Age must be between 0 and 120.");
        if (weightKg < 1 || weightKg > 300) throw new InvalidInputException("Weight must be between 1 and 300 kg.");
        if (TextUtil.isBlank(diagnosis)) throw new InvalidInputException("Diagnosis / symptoms cannot be empty.");
        this.patientId = TextUtil.clean(patientId);
        this.patientName = TextUtil.clean(patientName);
        this.age = age;
        this.weightKg = weightKg;
        this.allergies = TextUtil.clean(allergies);
        this.diagnosis = TextUtil.clean(diagnosis);
        this.timestamp = java.time.LocalDateTime.now().toString();
    }

    public abstract String getRole();
    public abstract String getTitle();
    protected abstract String buildContent(MedicationInventory inv) throws InvalidInputException;

    public final String generate(MedicationInventory inv) throws InvalidInputException {
        StringBuilder sb = new StringBuilder();
        sb.append("=== ").append(getTitle()).append(" ===\n");
        sb.append("Patient: ").append(patientName).append(" (").append(patientId).append("), ")
          .append(age).append(" yrs, ").append(TextUtil.fmt(weightKg)).append(" kg\n");
        sb.append("Allergies: ").append(allergies.isEmpty() ? "none recorded" : allergies).append("\n");
        sb.append("Diagnosis / symptoms: ").append(diagnosis).append("\n\n");
        sb.append(buildContent(inv));
        sb.append("\nNOTE: AI-generated suggestion. A licensed clinician must review it before use.\n");
        generatedText = sb.toString();
        return generatedText;
    }

    // ---- helpers shared by subclasses ----
    protected boolean matchesIndication(Medication m, String[] diagnosisTokens) {
        String[] ind = TextUtil.tokens(m.getIndications());
        for (int i = 0; i < diagnosisTokens.length; i++) {
            for (int j = 0; j < ind.length; j++) {
                if (TextUtil.looseMatch(diagnosisTokens[i], ind[j])) return true;
            }
        }
        return false;
    }

    /** Medications that fit the diagnosis, are allergy-safe and in stock. */
    protected Medication[] safeCandidates(MedicationInventory inv) {
        String[] dx = TextUtil.tokens(diagnosis);
        Medication[] all = inv.toArray();
        Medication[] safe = new Medication[all.length];
        int n = 0;
        for (int i = 0; i < all.length; i++) {
            if (matchesIndication(all[i], dx)
                    && AllergyScanner.scan(all[i], allergies).length == 0
                    && all[i].getStock() > 0) {
                safe[n] = all[i];
                n++;
            }
        }
        Medication[] result = new Medication[n];
        for (int i = 0; i < n; i++) result[i] = safe[i];
        return result;
    }

    public String toFileLine() {
        return getRole() + "|" + patientId + "|" + patientName + "|" + age + "|" + weightKg + "|"
                + allergies + "|" + diagnosis + "|" + timestamp + "|" + TextUtil.escape(generatedText);
    }

    void restore(String timestamp, String text) { this.timestamp = timestamp; this.generatedText = text; }

    public String getPatientId() { return patientId; }
    public String getPatientName() { return patientName; }
    public int getAge() { return age; }
    public double getWeightKg() { return weightKg; }
    public String getAllergies() { return allergies; }
    public String getDiagnosis() { return diagnosis; }
    public String getTimestamp() { return timestamp; }
    public String getGeneratedText() { return generatedText; }
}
