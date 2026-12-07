
package security;

public class ArrayUtils {

    /** Null-safe, case-insensitive string equality using charAt. */
    public static boolean equalsIgnoreCase(String a, String b) {
        if (a == null || b == null) return a == b;
        if (a.length() != b.length()) return false;
        for (int i = 0; i < a.length(); i++) {
            if (Character.toLowerCase(a.charAt(i)) != Character.toLowerCase(b.charAt(i)))
                return false;
        }
        return true;
    }

    /** Index of target among the first `count` items, or -1. */
    public static int indexOfIgnoreCase(String[] arr, int count, String target) {
        for (int i = 0; i < count; i++) {
            if (equalsIgnoreCase(arr[i], target)) return i;
        }
        return -1;
    }

    /** Case-insensitive substring search using charAt. */
    public static boolean containsIgnoreCase(String text, String needle) {
        if (text == null || needle == null) return false;
        int n = text.length(), m = needle.length();
        if (m == 0) return true;
        for (int i = 0; i <= n - m; i++) {
            int j = 0;
            while (j < m && Character.toLowerCase(text.charAt(i + j))
                         == Character.toLowerCase(needle.charAt(j))) j++;
            if (j == m) return true;
        }
        return false;
    }
}
