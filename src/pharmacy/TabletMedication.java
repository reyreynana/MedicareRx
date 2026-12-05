/** Fixed-strength tablet. Dose = strength x tablets per dose; child 50%, elderly 75%. */
public class TabletMedication extends Medication {
    private final double strengthMg;
    private final int tabletsPerDose;

    public TabletMedication(String id, String name, String ingredient, String allergenTags,
                            String indications, int stock, double unitPrice, int reorderLevel,
                            int dosesPerDay, double strengthMg, int tabletsPerDose) throws InvalidInputException {
        super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
        if (strengthMg <= 0) throw new InvalidInputException("Tablet strength must be positive.");
        if (tabletsPerDose <= 0) throw new InvalidInputException("Tablets per dose must be positive.");
        this.strengthMg = strengthMg;
        this.tabletsPerDose = tabletsPerDose;
    }

    @Override public String getType() { return "TABLET"; }

    @Override
    public double calculateDoseMg(double weightKg, int ageYears) throws InvalidInputException {
        validatePatient(weightKg, ageYears);
        double dose = strengthMg * tabletsPerDose;
        if (ageYears < 12) dose = dose * 0.5;
        else if (ageYears >= 65) dose = dose * 0.75;
        return round1(dose);
    }

    @Override
    public String getDosingInstruction(double weightKg, int ageYears) throws InvalidInputException {
        double dose = calculateDoseMg(weightKg, ageYears);
        return "Take " + TextUtil.fmt(dose / strengthMg) + " tablet(s) (" + TextUtil.fmt(dose)
                + " mg) " + getDosesPerDay() + " time(s) daily.";
    }

    @Override public String getAdministrationNote() {
        return "Give with a glass of water; confirm the patient can swallow tablets safely.";
    }

    @Override protected String extraFields() { return strengthMg + "|" + tabletsPerDose; }
}
