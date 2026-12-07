
package security;

import model.StaffAccount;

public class AttendingDoctor extends StaffAccount {
    public AttendingDoctor(String staffId, String name, String department) {
        super(staffId, name, department);
    }
    @Override public String getRoleName() { return "ATTENDING_DOCTOR"; }
    @Override public boolean canViewSection(String s) { return s != null; } // all zones
    @Override public boolean canWritePrescription() { return true; }
    @Override public boolean canGenerateAiPlan() { return true; }
}
