import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;

/**
 * History of generated AI suggestions in a plain array + counter, saved to a text file.
 * Line: ROLE|PatientID|Name|Age|Weight|Allergies|Diagnosis|Timestamp|Text(\n escaped)
 */
public class SuggestionLog {
    private AISuggestion[] entries = new AISuggestion[10];
    private int count = 0;

    public int getCount() { return count; }

    public void add(AISuggestion s) {
        if (count == entries.length) {
            AISuggestion[] bigger = new AISuggestion[entries.length * 2];
            for (int i = 0; i < count; i++) bigger[i] = entries[i];
            entries = bigger;
        }
        entries[count] = s;
        count++;
    }

    public AISuggestion getAt(int index) { return entries[index]; }

    public AISuggestion[] findByPatient(String patientId) {
        AISuggestion[] tmp = new AISuggestion[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            if (entries[i].getPatientId().equalsIgnoreCase(patientId.trim())) { tmp[n] = entries[i]; n++; }
        }
        AISuggestion[] result = new AISuggestion[n];
        for (int i = 0; i < n; i++) result[i] = tmp[i];
        return result;
    }

    public void save(String path) throws IOException {
        try (BufferedWriter w = new BufferedWriter(new FileWriter(path))) {
            for (int i = 0; i < count; i++) { w.write(entries[i].toFileLine()); w.newLine(); }
        }
    }

    public void load(String path) throws IOException, InvalidInputException {
        entries = new AISuggestion[10];
        count = 0;
        File f = new File(path);
        if (!f.exists()) return;
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            int lineNo = 0;
            while ((line = r.readLine()) != null) {
                lineNo++;
                if (line.trim().isEmpty()) continue;
                String[] p = line.split("\\|", 9);
                if (p.length != 9) throw new InvalidInputException("Suggestion log line " + lineNo + " is corrupted.");
                try {
                    AISuggestion s = AISuggestionFactory.create(p[0], p[1], p[2], Integer.parseInt(p[3]),
                            Double.parseDouble(p[4]), p[5], p[6]);
                    s.restore(p[7], TextUtil.unescape(p[8]));
                    add(s);
                } catch (NumberFormatException e) {
                    throw new InvalidInputException("Suggestion log line " + lineNo + ": invalid number.");
                }
            }
        }
    }
}
