
package security;

import model.StaffAccount;

public class BillingOfficer extends StaffAccount {
    
    public BillingOfficer(String staffId, String name, String department) {
        super(staffId, name, department);
    }
    @Override public String getRoleName() { return "BILLING_OFFICER"; }
    @Override public boolean canViewSection(String s) { return Sections.DEMOGRAPHICS.equals(s); }
    @Override public boolean canWritePrescription() { return false; }
    @Override public boolean canGenerateAiPlan() { return false; }
}
