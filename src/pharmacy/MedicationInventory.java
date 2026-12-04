import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

/**
 * Medication inventory stored in a PLAIN ARRAY with a separate counter (no Collections).
 * File format (one per line, '|' separated):
 * TYPE|ID|Name|Ingredient|AllergenTags|Indications|Stock|Price|ReorderLevel|DosesPerDay|Extra1|Extra2
 */
public class MedicationInventory {
    private Medication[] items = new Medication[10];
    private int count = 0;

    public int getCount() { return count; }

    /** Adds a medication; grows the array manually when it is full. */
    public void add(Medication m) throws DuplicateMedicationException {
        if (indexOf(m.getId()) != -1) throw new DuplicateMedicationException(m.getId());
        if (count == items.length) {
            Medication[] bigger = new Medication[items.length * 2];
            for (int i = 0; i < count; i++) bigger[i] = items[i];
            items = bigger;
        }
        items[count] = m;
        count++;
    }

    private int indexOf(String id) {
        for (int i = 0; i < count; i++) {
            if (items[i].getId().equalsIgnoreCase(id.trim())) return i;
        }
        return -1;
    }

    public Medication findById(String id) throws MedicationNotFoundException {
        int idx = indexOf(id == null ? "" : id);
        if (idx == -1) throw new MedicationNotFoundException(id);
        return items[idx];
    }

    /** Removes a medication and shifts the remaining elements left. */
    public void remove(String id) throws MedicationNotFoundException {
        int idx = indexOf(id == null ? "" : id);
        if (idx == -1) throw new MedicationNotFoundException(id);
        for (int i = idx; i < count - 1; i++) items[i] = items[i + 1];
        items[count - 1] = null;
        count--;
    }

    public void restock(String id, int qty) throws MedicationNotFoundException, InvalidInputException {
        findById(id).addStock(qty);
    }

    /**
     * Prescribe/dispense: runs the allergy scan first, then deducts stock.
     * Throws MedicationNotFoundException, AllergyConflictException,
     * InsufficientStockException or InvalidInputException.
     */
    public Medication prescribe(String id, String patientAllergies, int qty)
            throws MedicationNotFoundException, AllergyConflictException,
                   InsufficientStockException, InvalidInputException {
        Medication m = findById(id);
        AllergyScanner.checkOrThrow(m, patientAllergies);
        m.removeStock(qty);
        return m;
    }

    /** Copy of the stored items as an exactly-sized array. */
    public Medication[] toArray() {
        Medication[] copy = new Medication[count];
        for (int i = 0; i < count; i++) copy[i] = items[i];
        return copy;
    }

    public Medication[] getLowStock() {
        Medication[] low = new Medication[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (items[i].isLowStock()) { low[n] = items[i]; n++; }
        }
        Medication[] result = new Medication[n];
        for (int i = 0; i < n; i++) result[i] = low[i];
        return result;
    }

    // ---------------- FILE I/O ----------------
    public void save(String path) throws IOException {
        try (BufferedWriter w = new BufferedWriter(new FileWriter(path))) {
            w.write("# TYPE|ID|Name|Ingredient|AllergenTags|Indications|Stock|Price|ReorderLevel|DosesPerDay|Extra1|Extra2");
            w.newLine();
            for (int i = 0; i < count; i++) {
                w.write(items[i].toFileLine());
                w.newLine();
            }
        }
    }

    /** Replaces the current contents with the file contents. Missing file = empty inventory. */
    public void load(String path) throws IOException, InvalidInputException {
        items = new Medication[10];
        count = 0;
        File f = new File(path);
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            int lineNo = 0;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty() || line.startsWith("#")) continue;
                try {
                    add(parseLine(line));
                } catch (DuplicateMedicationException e) {
                    throw new InvalidInputException("Line " + lineNo + ": " + e.getMessage());
                } catch (InvalidInputException e) {
                    throw new InvalidInputException("Line " + lineNo + ": " + e.getMessage());
                }
            }
        }
    }

    static Medication parseLine(String line) throws InvalidInputException {
        String[] f = line.split("\\|", -1);
        if (f.length != 12) throw new InvalidInputException("Expected 12 fields but found " + f.length);
        try {
            int stock = Integer.parseInt(f[6].trim());
            double price = Double.parseDouble(f[7].trim());
            int reorder = Integer.parseInt(f[8].trim());
            int dpd = Integer.parseInt(f[9].trim());
            switch (f[0].trim().toUpperCase()) {
                case "TABLET":
                    return new TabletMedication(f[1], f[2], f[3], f[4], f[5], stock, price, reorder, dpd,
                            Double.parseDouble(f[10].trim()), Integer.parseInt(f[11].trim()));
                case "LIQUID":
                    return new LiquidMedication(f[1], f[2], f[3], f[4], f[5], stock, price, reorder, dpd,
                            Double.parseDouble(f[10].trim()), Double.parseDouble(f[11].trim()));
                case "INJECTABLE":
                    return new InjectableMedication(f[1], f[2], f[3], f[4], f[5], stock, price, reorder, dpd,
                            Double.parseDouble(f[10].trim()), Double.parseDouble(f[11].trim()));
                default:
                    throw new InvalidInputException("Unknown medication type: " + f[0]);
            }
        } catch (NumberFormatException e) {
            throw new InvalidInputException("Invalid number in line: " + e.getMessage());
        }
    }
}
