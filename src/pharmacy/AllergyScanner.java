/** Checks a medication against a patient's allergy list, e.g. "penicillin; sulfa". */
public class AllergyScanner {

    /** Returns the patient allergens that match this medication (empty array = safe). */
    public static String[] scan(Medication m, String patientAllergies) {
        String[] patient = TextUtil.tokens(patientAllergies);
        String[] medTerms = TextUtil.tokens(m.getIngredient() + ";" + m.getName() + ";" + m.getAllergenTags());
        String[] hits = new String[patient.length];
        int hitCount = 0;
        for (int i = 0; i < patient.length; i++) {
            for (int j = 0; j < medTerms.length; j++) {
                if (TextUtil.looseMatch(medTerms[j], patient[i])) {
                    hits[hitCount] = patient[i];
                    hitCount++;
                    break;
                }
            }
        }
        return TextUtil.shrink(hits, hitCount);
    }

    public static void checkOrThrow(Medication m, String patientAllergies) throws AllergyConflictException {
        String[] hits = scan(m, patientAllergies);
        if (hits.length > 0) throw new AllergyConflictException(m.getName(), TextUtil.join(hits));
    }

    /** Scans the whole inventory; returns one warning line per unsafe medication. */
    public static String[] scanInventory(MedicationInventory inv, String patientAllergies) {
        Medication[] all = inv.toArray();
        String[] warnings = new String[all.length];
        int n = 0;
        for (int i = 0; i < all.length; i++) {
            String[] hits = scan(all[i], patientAllergies);
            if (hits.length > 0) {
                warnings[n] = all[i].getId() + " " + all[i].getName() + " -> " + TextUtil.join(hits);
                n++;
            }
        }
        return TextUtil.shrink(warnings, n);
    }
}
