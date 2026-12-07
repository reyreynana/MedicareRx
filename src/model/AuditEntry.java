
package model;

public class AuditEntry {
    
    private final String logId, staffId, staffRole, patientId, action;
    private final boolean accessGranted;

    public AuditEntry(String logId, String staffId, String staffRole,
                      String patientId, String action, boolean accessGranted) {
        this.logId = logId;
        this.staffId = staffId;
        this.staffRole = staffRole;
        this.patientId = patientId;
        this.action = action;
        this.accessGranted = accessGranted;
    }

    public String getLogId() { return logId; }
    public String getStaffId() { return staffId; }
    public String getStaffRole() { return staffRole; }
    public String getPatientId() { return patientId; }
    public String getAction() { return action; }
    public boolean isAccessGranted() { return accessGranted; }
    
}
