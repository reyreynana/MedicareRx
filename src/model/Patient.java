
package model;

import security.ArrayUtils;

public class Patient {
    private final String patientId;
    private final String fullName;
    private final int age;
    private final double weightKg;

    // Segmented clinical fields for Zero-Trust redaction
    private final String generalDiagnosis;
    private final String psychiatricNotes;

    // Plain array + integer counter for allergies
    private final String[] allergies = new String[15];
    private int allergyCount = 0;

    public Patient(String patientId, String fullName, int age, double weightKg,
                   String generalDiagnosis, String psychiatricNotes) {
        this.patientId = patientId;
        this.fullName = fullName;
        this.age = age;
        this.weightKg = weightKg;
        this.generalDiagnosis = generalDiagnosis;
        this.psychiatricNotes = psychiatricNotes;
    }

    public boolean addAllergy(String allergen) {
        if (allergyCount >= allergies.length) {
            return false; // Fixed array is full
        }
        for (int i = 0; i < allergyCount; i++) {
            if (ArrayUtils.equalsIgnoreCase(allergies[i], allergen)) {
                return false; // Avoid duplicate allergy entries
            }
        }
        allergies[allergyCount] = allergen;
        allergyCount++;
        return true;
    }

    // Getters
    public String getPatientId() { return patientId; }
    public String getFullName() { return fullName; }
    public int getAge() { return age; }
    public double getWeightKg() { return weightKg; }
    public String getGeneralDiagnosis() { return generalDiagnosis; }
    public String getPsychiatricNotes() { return psychiatricNotes; }
    public String[] getAllergies() { return allergies; }
    public int getAllergyCount() { return allergyCount; }
}