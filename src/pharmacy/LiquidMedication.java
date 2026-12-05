/** Oral liquid. Dose is weight based: mg per kg, converted to ml using the concentration. */
public class LiquidMedication extends Medication {
    private final double mgPerKg;
    private final double concentrationMgPerMl;

    public LiquidMedication(String id, String name, String ingredient, String allergenTags,
                            String indications, int stock, double unitPrice, int reorderLevel,
                            int dosesPerDay, double mgPerKg, double concentrationMgPerMl) throws InvalidInputException {
        super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
        if (mgPerKg <= 0) throw new InvalidInputException("mg per kg must be positive.");
        if (concentrationMgPerMl <= 0) throw new InvalidInputException("Concentration must be positive.");
        this.mgPerKg = mgPerKg;
        this.concentrationMgPerMl = concentrationMgPerMl;
    }

    @Override public String getType() { return "LIQUID"; }

    @Override
    public double calculateDoseMg(double weightKg, int ageYears) throws InvalidInputException {
        validatePatient(weightKg, ageYears);
        return round1(mgPerKg * weightKg);
    }

    @Override
    public String getDosingInstruction(double weightKg, int ageYears) throws InvalidInputException {
        double dose = calculateDoseMg(weightKg, ageYears);
        return "Give " + TextUtil.fmt(dose / concentrationMgPerMl) + " ml (" + TextUtil.fmt(dose)
                + " mg) " + getDosesPerDay() + " time(s) daily.";
    }

    @Override public String getAdministrationNote() {
        return "Measure with an oral syringe or dosing cup, not a household spoon; shake well before use.";
    }

    @Override protected String extraFields() { return mgPerKg + "|" + concentrationMgPerMl; }
}
