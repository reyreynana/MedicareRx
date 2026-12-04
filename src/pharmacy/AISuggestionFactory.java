/** Picks the right AISuggestion subclass for a staff role (polymorphism in action). */
public class AISuggestionFactory {
    public static AISuggestion create(String role, String patientId, String patientName, int age,
                                      double weightKg, String allergies, String diagnosis)
            throws InvalidInputException {
        String r = (role == null) ? "" : role.trim().toUpperCase();
        switch (r) {
            case "DOCTOR":
                return new DoctorAISuggestion(patientId, patientName, age, weightKg, allergies, diagnosis);
            case "NURSE":
                return new NurseAISuggestion(patientId, patientName, age, weightKg, allergies, diagnosis);
            case "FRONTDESK":
                return new FrontDeskAISuggestion(patientId, patientName, age, weightKg, allergies, diagnosis);
            default:
                throw new InvalidInputException("Unknown role for AI suggestion: " + role);
        }
    }
}
