/** Injectable. Dose is weight based but capped at a maximum single dose. */
public class InjectableMedication extends Medication {
    private final double mgPerKg;
    private final double maxDoseMg;

    public InjectableMedication(String id, String name, String ingredient, String allergenTags,
                                String indications, int stock, double unitPrice, int reorderLevel,
                                int dosesPerDay, double mgPerKg, double maxDoseMg) throws InvalidInputException {
        super(id, name, ingredient, allergenTags, indications, stock, unitPrice, reorderLevel, dosesPerDay);
        if (mgPerKg <= 0) throw new InvalidInputException("mg per kg must be positive.");
        if (maxDoseMg <= 0) throw new InvalidInputException("Maximum dose must be positive.");
        this.mgPerKg = mgPerKg;
        this.maxDoseMg = maxDoseMg;
    }

    @Override public String getType() { return "INJECTABLE"; }

    @Override
    public double calculateDoseMg(double weightKg, int ageYears) throws InvalidInputException {
        validatePatient(weightKg, ageYears);
        return round1(Math.min(mgPerKg * weightKg, maxDoseMg));
    }

    @Override
    public String getDosingInstruction(double weightKg, int ageYears) throws InvalidInputException {
        double dose = calculateDoseMg(weightKg, ageYears);
        String capped = (mgPerKg * weightKg > maxDoseMg) ? " (capped at maximum single dose)" : "";
        return "Inject " + TextUtil.fmt(dose) + " mg" + capped + ", " + getDosesPerDay() + " time(s) daily.";
    }

    @Override public String getAdministrationNote() {
        return "Use aseptic technique; observe the patient for 30 minutes after injection.";
    }

    @Override protected String extraFields() { return mgPerKg + "|" + maxDoseMg; }
}
