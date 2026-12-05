import java.io.File;

/** Plain-Java test runner (no JUnit needed). Run: java Backend2Test */
public class Backend2Test {
    static int passed = 0, failed = 0;

    static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("  PASS  " + name); }
        else    { failed++; System.out.println("  FAIL  " + name); }
    }

    public static void main(String[] args) throws Exception {
        MedicationInventory inv = new MedicationInventory();

        System.out.println("[1] Inventory + inheritance");
        inv.add(new TabletMedication("M001", "Paracetamol 500mg", "paracetamol", "acetaminophen", "fever;pain", 100, 0.3, 30, 4, 500, 2));
        inv.add(new TabletMedication("M002", "Amoxicillin 500mg", "amoxicillin", "penicillin;beta-lactam", "infection", 60, 0.8, 20, 3, 500, 1));
        inv.add(new TabletMedication("M003", "Ibuprofen 400mg", "ibuprofen", "nsaid", "pain;fever", 8, 0.5, 25, 3, 400, 1));
        inv.add(new LiquidMedication("M004", "Paracetamol Syrup", "paracetamol", "acetaminophen", "fever", 15, 5.5, 10, 4, 15, 24));
        inv.add(new InjectableMedication("M006", "Ceftriaxone Inj", "ceftriaxone", "cephalosporin;penicillin", "infection", 12, 12, 10, 1, 50, 2000));
        check("count is 5", inv.getCount() == 5);
        check("find by id (case-insensitive)", inv.findById("m001").getName().equals("Paracetamol 500mg"));

        System.out.println("[2] Dosing (polymorphism)");
        check("tablet adult = 1000 mg", inv.findById("M001").calculateDoseMg(70, 30) == 1000.0);
        check("tablet child = 500 mg", inv.findById("M001").calculateDoseMg(25, 8) == 500.0);
        check("tablet elderly = 750 mg", inv.findById("M001").calculateDoseMg(60, 70) == 750.0);
        check("liquid 20kg = 300 mg", inv.findById("M004").calculateDoseMg(20, 6) == 300.0);
        check("liquid instruction 12.5 ml", inv.findById("M004").getDosingInstruction(20, 6).contains("12.5 ml"));
        check("injectable capped at 2000", inv.findById("M006").calculateDoseMg(70, 30) == 2000.0);

        System.out.println("[3] Allergy scan");
        check("penicillin blocks amoxicillin", AllergyScanner.scan(inv.findById("M002"), "penicillin").length == 1);
        check("penicillin cross-blocks ceftriaxone", AllergyScanner.scan(inv.findById("M006"), "Penicillin").length == 1);
        check("sulfa does not block paracetamol", AllergyScanner.scan(inv.findById("M001"), "sulfa; latex").length == 0);
        check("scanInventory finds 2 unsafe", AllergyScanner.scanInventory(inv, "penicillin").length == 2);

        System.out.println("[4] Custom exceptions");
        boolean allergy = false, stock = false, notFound = false, dup = false, invalid = false, invalidDose = false;
        try { inv.prescribe("M002", "penicillin", 1); } catch (AllergyConflictException e) { allergy = true; }
        try { inv.prescribe("M003", "", 50); } catch (InsufficientStockException e) { stock = e.getAvailable() == 8; }
        try { inv.findById("X999"); } catch (MedicationNotFoundException e) { notFound = true; }
        try { inv.add(new TabletMedication("M001", "Dup", "x", "", "", 1, 1, 1, 1, 1, 1)); } catch (DuplicateMedicationException e) { dup = true; }
        try { new TabletMedication("M100", "Bad", "x", "", "", -5, 1, 1, 1, 1, 1); } catch (InvalidInputException e) { invalid = true; }
        try { inv.findById("M001").calculateDoseMg(-3, 30); } catch (InvalidInputException e) { invalidDose = true; }
        check("AllergyConflictException", allergy);
        check("InsufficientStockException", stock);
        check("MedicationNotFoundException", notFound);
        check("DuplicateMedicationException", dup);
        check("InvalidInputException (negative stock)", invalid);
        check("InvalidInputException (negative weight)", invalidDose);

        System.out.println("[5] Prescribe, restock, remove, low stock");
        inv.prescribe("M001", "sulfa", 10);
        check("stock 100 -> 90", inv.findById("M001").getStock() == 90);
        inv.restock("M003", 50);
        check("restock 8 -> 58", inv.findById("M003").getStock() == 58);
        check("low stock list has M004? (15 > 10 so no)", inv.getLowStock().length == 0);
        inv.prescribe("M004", "", 8);
        check("M004 now low (7 <= 10)", inv.getLowStock().length == 1);
        inv.remove("M002");
        check("remove shifts array, count 4", inv.getCount() == 4);
        boolean gone = false;
        try { inv.findById("M002"); } catch (MedicationNotFoundException e) { gone = true; }
        check("removed item not found", gone);

        System.out.println("[6] File I/O round trip");
        inv.save("test_medications.txt");
        MedicationInventory reloaded = new MedicationInventory();
        reloaded.load("test_medications.txt");
        check("reloaded count equals saved", reloaded.getCount() == inv.getCount());
        check("reloaded stock preserved", reloaded.findById("M001").getStock() == 90);
        check("reloaded type preserved (LIQUID)", reloaded.findById("M004").getType().equals("LIQUID"));
        check("reloaded dose still 2000 cap", reloaded.findById("M006").calculateDoseMg(70, 30) == 2000.0);
        MedicationInventory seed = new MedicationInventory();
        seed.load("medications.txt");
        check("seed file loads 8 medications", seed.getCount() == 8);
        MedicationInventory missing = new MedicationInventory();
        missing.load("does_not_exist.txt");
        check("missing file = empty inventory", missing.getCount() == 0);
        boolean corrupt = false;
        java.io.FileWriter fw = new java.io.FileWriter("test_bad.txt");
        fw.write("TABLET|M1|only|three|fields\n"); fw.close();
        try { new MedicationInventory().load("test_bad.txt"); } catch (InvalidInputException e) { corrupt = e.getMessage().contains("Line 1"); }
        check("corrupt line -> InvalidInputException with line number", corrupt);

        System.out.println("[7] AI suggestions (3 subclasses)");
        MedicationInventory ai = new MedicationInventory();
        ai.load("medications.txt");
        AISuggestion doc = AISuggestionFactory.create("doctor", "P001", "Ali", 30, 70, "penicillin", "infection, fever");
        AISuggestion nur = AISuggestionFactory.create("NURSE", "P001", "Ali", 30, 70, "penicillin", "infection, fever");
        AISuggestion fd = AISuggestionFactory.create("FRONTDESK", "P001", "Ali", 30, 70, "penicillin", "infection, fever");
        String d = doc.generate(ai), n = nur.generate(ai), f = fd.generate(ai);
        check("factory returns right subclasses", doc instanceof DoctorAISuggestion && nur instanceof NurseAISuggestion && fd instanceof FrontDeskAISuggestion);
        check("doctor plan BLOCKS amoxicillin", d.contains("[BLOCKED] Amoxicillin"));
        check("doctor plan recommends paracetamol with dose", d.contains("[SAFE] Paracetamol 500mg") && d.contains("1000 mg"));
        check("nurse checklist has administration note", n.contains("5 rights") && n.contains("oral syringe"));
        check("nurse list excludes blocked drug", !n.contains("Amoxicillin"));
        check("front desk order plan lists Ibuprofen (low stock)", f.contains("ORDER") && f.contains("Ibuprofen"));
        check("front desk has no dosing detail", !f.contains("mg)") );
        check("child gets reduced dose", AISuggestionFactory.create("DOCTOR", "P2", "Mia", 6, 20, "", "fever").generate(ai).contains("500 mg"));
        boolean badRole = false, badAge = false;
        try { AISuggestionFactory.create("JANITOR", "P1", "A", 30, 70, "", "fever"); } catch (InvalidInputException e) { badRole = true; }
        try { AISuggestionFactory.create("DOCTOR", "P1", "A", 200, 70, "", "fever"); } catch (InvalidInputException e) { badAge = true; }
        check("unknown role rejected", badRole);
        check("invalid age rejected", badAge);

        System.out.println("[8] Suggestion log file I/O");
        SuggestionLog log = new SuggestionLog();
        log.add(doc); log.add(nur); log.add(fd);
        log.save("test_suggestions.txt");
        SuggestionLog log2 = new SuggestionLog();
        log2.load("test_suggestions.txt");
        check("log reloaded 3 entries", log2.getCount() == 3);
        check("log keeps subclass type", log2.getAt(0) instanceof DoctorAISuggestion);
        check("log keeps multi-line text", log2.getAt(0).getGeneratedText().equals(d));
        check("findByPatient works", log2.findByPatient("p001").length == 3);

        new File("test_medications.txt").delete();
        new File("test_bad.txt").delete();
        new File("test_suggestions.txt").delete();
        System.out.println("\nRESULT: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
