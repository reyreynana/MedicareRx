
package security;

import model.StaffAccount;

public class TriageNurse extends StaffAccount {
    public TriageNurse(String staffId, String name, String department) {
        super(staffId, name, department);
    }
    @Override public String getRoleName() { return "TRIAGE_NURSE"; }
    @Override public boolean canViewSection(String s) {
        return Sections.DEMOGRAPHICS.equals(s) || Sections.GENERAL_CLINICAL.equals(s);
    }
    @Override public boolean canWritePrescription() { return false; }
    @Override public boolean canGenerateAiPlan() { return true; }
}