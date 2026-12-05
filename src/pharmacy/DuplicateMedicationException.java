/** Thrown when adding a medication whose ID already exists. */
public class DuplicateMedicationException extends Exception {
    public DuplicateMedicationException(String medicationId) {
        super("Medication ID already exists: " + medicationId);
    }
}
