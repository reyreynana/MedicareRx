
package security;

/** Shared names for the three security zones, plus the redaction marker. */
public class Sections {
    public static final String DEMOGRAPHICS = "DEMOGRAPHICS";           // id, name, age
    public static final String GENERAL_CLINICAL = "GENERAL_CLINICAL";   // diagnosis, weight, allergies
    public static final String PSYCHIATRIC_NOTES = "PSYCHIATRIC_NOTES";
    public static final String REDACTED = "[REDACTED - INSUFFICIENT CLEARANCE]";
}
