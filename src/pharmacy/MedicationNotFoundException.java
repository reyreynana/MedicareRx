/** Thrown when a medication ID does not exist in the inventory. */
public class MedicationNotFoundException extends Exception {
    private final String medicationId;
    public MedicationNotFoundException(String medicationId) {
        super("Medication not found: " + medicationId);
        this.medicationId = medicationId;
    }
    public String getMedicationId() { return medicationId; }
}
