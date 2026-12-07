
package model;

public abstract class StaffAccount {
    protected String staffId;
    protected String name;
    protected String department;

    public StaffAccount(String staffId, String name, String department) {
        this.staffId = staffId;
        this.name = name;
        this.department = department;
    }

    // Polymorphic contracts overridden by every hospital role
    public abstract String getRoleName();
    public abstract boolean canViewSection(String sectionName);
    public abstract boolean canWritePrescription();
    public abstract boolean canGenerateAiPlan();

    public String getStaffId() { return staffId; }
    public String getName() { return name; }
    public String getDepartment() { return department; }
}
