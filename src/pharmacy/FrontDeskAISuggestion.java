/** Front desk view: pharmacy order plan (restock list + cost) and visit readiness. No clinical detail. */
public class FrontDeskAISuggestion extends AISuggestion {

    public FrontDeskAISuggestion(String patientId, String patientName, int age, double weightKg,
                                 String allergies, String diagnosis) throws InvalidInputException {
        super(patientId, patientName, age, weightKg, allergies, diagnosis);
    }

    @Override public String getRole() { return "FRONTDESK"; }
    @Override public String getTitle() { return "AI Order Plan (Front Desk)"; }

    @Override
    protected String buildContent(MedicationInventory inv) {
        StringBuilder sb = new StringBuilder();
        Medication[] low = inv.getLowStock();
        double total = 0;

        sb.append("1) RESTOCK ORDER PLAN (target = 2 x reorder level)\n");
        if (low.length == 0) sb.append("  - All stock levels are healthy.\n");
        for (int i = 0; i < low.length; i++) {
            int qty = Math.max(low[i].getReorderLevel() * 2 - low[i].getStock(), 1);
            double cost = qty * low[i].getUnitPrice();
            total += cost;
            sb.append("  - ORDER ").append(qty).append(" x ").append(low[i].getName())
              .append(" (stock ").append(low[i].getStock()).append("/").append(low[i].getReorderLevel())
              .append(") = RM ").append(TextUtil.fmt(cost)).append("\n");
        }
        if (low.length > 0) sb.append("  Estimated total: RM ").append(TextUtil.fmt(total)).append("\n");

        sb.append("\n2) VISIT READINESS\n");
        int ready = safeCandidates(inv).length;
        sb.append("  - ").append(ready).append(" in-stock medication option(s) match this visit.\n");
        if (ready == 0) sb.append("  - Alert the pharmacy: stock may be needed for this patient.\n");
        sb.append("  - Confirm the patient's allergy list is up to date at check-in.\n");
        return sb.toString();
    }
}
