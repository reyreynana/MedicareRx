/**
 * SHARED MODEL 1 - Abstract parent of every medication type.
 * Subclasses override: getType(), calculateDoseMg(), getDosingInstruction(),
 * getAdministrationNote() and extraFields().
 */
public abstract class Medication {
    private final String id;
    private final String name;
    private final String ingredient;
    private final String allergenTags;   // e.g. "penicillin;beta-lactam"
    private final String indications;   // e.g. "fever;pain"
    private int stock;
    private final double unitPrice;
    private final int reorderLevel;
    private final int dosesPerDay;

    protected Medication(String id, String name, String ingredient, String allergenTags,
                         String indications, int stock, double unitPrice,
                         int reorderLevel, int dosesPerDay) throws InvalidInputException {
        if (TextUtil.isBlank(id)) throw new InvalidInputException("Medication ID cannot be empty.");
        if (TextUtil.isBlank(name)) throw new InvalidInputException("Medication name cannot be empty.");
        if (TextUtil.isBlank(ingredient)) throw new InvalidInputException("Active ingredient cannot be empty.");
        if (stock < 0) throw new InvalidInputException("Stock cannot be negative.");
        if (unitPrice < 0) throw new InvalidInputException("Price cannot be negative.");
        if (reorderLevel < 0) throw new InvalidInputException("Reorder level cannot be negative.");
        if (dosesPerDay < 1 || dosesPerDay > 6) throw new InvalidInputException("Doses per day must be 1-6.");
        this.id = TextUtil.clean(id);
        this.name = TextUtil.clean(name);
        this.ingredient = TextUtil.clean(ingredient);
        this.allergenTags = TextUtil.clean(allergenTags);
        this.indications = TextUtil.clean(indications);
        this.stock = stock;
        this.unitPrice = unitPrice;
        this.reorderLevel = reorderLevel;
        this.dosesPerDay = dosesPerDay;
    }

    // ---- polymorphic behaviour ----
    public abstract String getType();
    public abstract double calculateDoseMg(double weightKg, int ageYears) throws InvalidInputException;
    public abstract String getDosingInstruction(double weightKg, int ageYears) throws InvalidInputException;
    public abstract String getAdministrationNote();
    protected abstract String extraFields();   // the last two columns of the file line

    // ---- shared behaviour ----
    public void addStock(int qty) throws InvalidInputException {
        if (qty <= 0) throw new InvalidInputException("Restock quantity must be positive.");
        stock += qty;
    }

    public void removeStock(int qty) throws InvalidInputException, InsufficientStockException {
        if (qty <= 0) throw new InvalidInputException("Quantity must be positive.");
        if (qty > stock) throw new InsufficientStockException(name, qty, stock);
        stock -= qty;
    }

    public boolean isLowStock() { return stock <= reorderLevel; }

    protected static void validatePatient(double weightKg, int ageYears) throws InvalidInputException {
        if (weightKg < 1 || weightKg > 300) throw new InvalidInputException("Weight must be between 1 and 300 kg.");
        if (ageYears < 0 || ageYears > 120) throw new InvalidInputException("Age must be between 0 and 120.");
    }

    protected static double round1(double v) { return Math.round(v * 10) / 10.0; }

    public String toFileLine() {
        return getType() + "|" + id + "|" + name + "|" + ingredient + "|" + allergenTags + "|"
                + indications + "|" + stock + "|" + unitPrice + "|" + reorderLevel + "|"
                + dosesPerDay + "|" + extraFields();
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getIngredient() { return ingredient; }
    public String getAllergenTags() { return allergenTags; }
    public String getIndications() { return indications; }
    public int getStock() { return stock; }
    public double getUnitPrice() { return unitPrice; }
    public int getReorderLevel() { return reorderLevel; }
    public int getDosesPerDay() { return dosesPerDay; }
}
