/** Small helpers for text handling. Uses plain arrays only (no Collections). */
public final class TextUtil {
    private TextUtil() { }

    public static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }

    /** Removes characters that would break the '|' separated text files. */
    public static String clean(String s) {
        if (s == null) return "";
        return s.replace('|', '/').replace('\r', ' ').replace('\n', ' ').trim();
    }

    /** Escapes multi-line text so it fits on one file line. */
    public static String escape(String s) {
        if (s == null) return "";
        return s.replace('|', '/').replace("\r", "").replace("\n", "\\n");
    }

    public static String unescape(String s) { return s.replace("\\n", "\n"); }

    /** Splits "a; b, c" into lower-case tokens {"a","b","c"} (plain array + counter). */
    public static String[] tokens(String s) {
        if (isBlank(s)) return new String[0];
        String[] raw = s.toLowerCase().split("[;,]");
        String[] out = new String[raw.length];
        int n = 0;
        for (int i = 0; i < raw.length; i++) {
            String t = raw[i].trim();
            if (!t.isEmpty()) { out[n] = t; n++; }
        }
        return shrink(out, n);
    }

    /** Copies the first n elements into a new exactly-sized array. */
    public static String[] shrink(String[] a, int n) {
        String[] r = new String[n];
        for (int i = 0; i < n; i++) r[i] = a[i];
        return r;
    }

    /** True if two terms are equal, or one contains the other (min length 3). */
    public static boolean looseMatch(String a, String b) {
        if (a.equals(b)) return true;
        if (b.length() >= 3 && a.contains(b)) return true;
        return a.length() >= 3 && b.contains(a);
    }

    public static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(a[i]);
        }
        return sb.toString();
    }

    /** 1-decimal number without Locale problems: 2.0 -> "2", 2.55 -> "2.6". */
    public static String fmt(double v) {
        double r = Math.round(v * 10) / 10.0;
        if (r == Math.rint(r)) return String.valueOf((long) r);
        return String.valueOf(r);
    }
}
