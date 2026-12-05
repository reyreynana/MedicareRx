/** Thrown when a medication conflicts with a known patient allergy. */
public class AllergyConflictException extends Exception {
    private final String medicationName;
    private final String allergen;
    public AllergyConflictException(String medicationName, String allergen) {
        super("ALLERGY ALERT: " + medicationName + " conflicts with patient allergy (" + allergen + ")");
        this.medicationName = medicationName;
        this.allergen = allergen;
    }
    public String getMedicationName() { return medicationName; }
    public String getAllergen() { return allergen; }
}
