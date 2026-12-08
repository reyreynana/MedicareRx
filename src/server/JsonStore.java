/* ============================================================================
 * JsonStore.java — a minimal JSON parser + writer (no external libraries)
 * ============================================================================
 * WHAT THIS FILE IS
 *   The server's tiny JSON toolkit, used for two jobs:
 *     1. PERSISTENCE: load()/save() read and write the data/*.json databases
 *        (staff, patients, pending prescriptions).
 *     2. API PLUMBING: parse() decodes incoming request bodies, and write()
 *        serialises every response the server sends.
 *
 *   It supports exactly the subset of JSON this app produces:
 *     objects {"key": value}, arrays [value], strings, numbers, booleans,
 *     null. Object key order is preserved (LinkedHashMap) so files and
 *   responses stay stable and diffable.
 *
 *   It deliberately does NOT handle exotic JSON (nested escapes beyond the
 *   standard ones, BOMs, duplicate keys) — VaultServer only ever feeds it
 *   JSON it produced itself.
 *
 * MAP OF THIS FILE
 *   1. Public API ....... parse / write / load / save
 *   2. Writer ........... turns Maps/Lists/values into JSON text
 *   3. Parser ........... turns JSON text back into Maps/Lists/values
 *
 * WHY HAND-ROLLED?
 *   The project constraint is "no dependencies, JDK only" — so instead of
 *   pulling in Jackson/Gson, this ~200-line class covers everything needed.
 * ==========================================================================*/

/* Default package — matches VaultServer and the pharmacy classes
 * (see the note at the top of VaultServer.java). */

import java.io.IOException;               // declared by file operations
import java.nio.charset.StandardCharsets; // files are UTF-8
import java.nio.file.Files;               // read/write whole files
import java.nio.file.Path;                // file locations
import java.util.ArrayList;               // JSON arrays -> List
import java.util.LinkedHashMap;           // JSON objects -> ordered Map
import java.util.List;                    // list type
import java.util.Map;                     // object type

final class JsonStore {

    private JsonStore() { } // utility class: no instances

    /* ======================================================================
     * 1. PUBLIC API — the four functions everything else goes through
     * ==================================================================== */

    /**
     * Parses a JSON document string into a Map.
     * The result contains: Map (object), List (array), String, Double/Long
     * (number), Boolean, or null — mirroring the JSON structure.
     *
     * @throws IllegalArgumentException when the text is not valid JSON
     */
    static Map<String, Object> parse(String json) {
        Parser p = new Parser(json);            // cursor over the text
        Object value = p.parseValue();          // parse the top-level value
        p.skipWhitespace();                     // ignore trailing spaces
        if (!p.atEnd()) {                       // junk after the value = malformed
            throw new IllegalArgumentException("Trailing characters in JSON at position " + p.pos);
        }
        if (value instanceof Map) {             // top level must be an object {…}
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) value;
            return m;
        }
        throw new IllegalArgumentException("Expected a JSON object at the top level.");
    }

    /**
     * Serialises a value tree into JSON text.
     * Accepted inputs: Map, List, String, Number, Boolean, null
     * (anything else falls back to a quoted string).
     */
    static String write(Object value) {
        StringBuilder sb = new StringBuilder(); // output buffer
        writeValue(sb, value);                  // recursive walk
        return sb.toString();
    }

    /**
     * Loads and parses a JSON file.
     *
     * @return the parsed object, or null when the file does not exist
     *         (first run) — callers use null to decide to seed demo data.
     */
    static Map<String, Object> load(Path file) throws IOException {
        if (!Files.isRegularFile(file)) return null; // missing = first run
        return parse(Files.readString(file, StandardCharsets.UTF_8));
    }

    /**
     * Serialises the value and writes it to a JSON file.
     * Never throws: on I/O failure it logs to stderr and keeps the app
     * running on the in-memory state (the next successful save recovers).
     */
    static void save(Path file, Object value) {
        try {
            Files.createDirectories(file.getParent()); // ensure data/ exists
            Files.writeString(file, write(value), StandardCharsets.UTF_8);
        } catch (IOException e) {
            System.err.println("Could not save " + file + ": " + e.getMessage());
        }
    }

    /* ======================================================================
     * 2. WRITER — value tree -> JSON text
     * ==================================================================== */

    /** Dispatches on the value's runtime type to the right serialiser. */
    private static void writeValue(StringBuilder sb, Object v) {
        if (v == null) { sb.append("null"); return; }                        // null literal
        if (v instanceof String s) { writeString(sb, s); return; }           // quoted + escaped
        if (v instanceof Boolean b) { sb.append(b ? "true" : "false"); return; } // bare literal
        if (v instanceof Double d) {                                         // number: trim ".0"
            // Whole doubles print without a decimal point (2.0 -> "2") so the
            // output matches what other JSON tools produce.
            if (d == Math.rint(d) && !d.isInfinite() && Math.abs(d) < 1e15) sb.append((long) (double) d);
            else sb.append(d);
            return;
        }
        if (v instanceof Number n) { sb.append(n); return; }                 // Long, Integer, …
        if (v instanceof Map) {                                              // object {…}
            sb.append('{');
            boolean first = true;                 // comma control between pairs
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeString(sb, String.valueOf(e.getKey())); // "key"
                sb.append(':');                              // separator
                writeValue(sb, e.getValue());                // value (recursive)
            }
            sb.append('}');
            return;
        }
        if (v instanceof List) {                                             // array […]
            sb.append('[');
            boolean first = true;                 // comma control between items
            for (Object item : (List<?>) v) {
                if (!first) sb.append(',');
                first = false;
                writeValue(sb, item);            // item (recursive)
            }
            sb.append(']');
            return;
        }
        // Unknown type: don't crash — serialise its toString as a string.
        writeString(sb, String.valueOf(v));
    }

    /** Writes a JSON string literal with all mandatory escapes. */
    private static void writeString(StringBuilder sb, String s) {
        sb.append('"');                       // opening quote
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");   // quote inside string
                case '\\' -> sb.append("\\\\");  // backslash
                case '\n' -> sb.append("\\n");   // newline
                case '\r' -> sb.append("\\r");   // carriage return
                case '\t' -> sb.append("\\t");   // tab
                default -> {
                    // Control characters below 0x20 must be unicode-escaped.
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);           // normal character
                }
            }
        }
        sb.append('"');                       // closing quote
    }

    /* ======================================================================
     * 3. PARSER — JSON text -> value tree
     *    A single cursor (pos) walks the text; parseValue() peeks at the next
     *    character and dispatches to the matching grammar rule.
     * ==================================================================== */

    private static final class Parser {
        final String src; // the whole JSON text
        int pos = 0;      // cursor position (index into src)

        Parser(String src) { this.src = src == null ? "" : src; }

        /* ---- cursor primitives ---- */

        boolean atEnd() { return pos >= src.length(); }              // consumed everything?

        void skipWhitespace() {                                       // spaces/tabs/newlines
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) pos++;
        }

        char peek() {                                                 // look at next char
            if (atEnd()) throw new IllegalArgumentException("Unexpected end of JSON.");
            return src.charAt(pos);
        }

        char next() {                                                 // consume next char
            char c = peek();
            pos++;
            return c;
        }

        /* ---- grammar rules ---- */

        /** value := object | array | string | number | true | false | null */
        Object parseValue() {
            skipWhitespace();                    // ignore leading spaces
            char c = peek();                     // dispatch on first char
            switch (c) {
                case '{': return parseObject();  // {…}
                case '[': return parseArray();   // […]
                case '"': return parseString();  // "…"
                case 't': expect("true"); return Boolean.TRUE;    // literal
                case 'f': expect("false"); return Boolean.FALSE;  // literal
                case 'n': expect("null"); return null;            // literal
                default: return parseNumber();  // -12.5e3 etc.
            }
        }

        /** object := { "key" : value (, "key" : value)* } */
        private Map<String, Object> parseObject() {
            next(); // consume '{'
            Map<String, Object> map = new LinkedHashMap<>(); // preserves key order
            skipWhitespace();
            if (peek() == '}') { next(); return map; }       // empty object {}
            while (true) {                                   // key/value pairs
                skipWhitespace();
                String key = parseString();                  // keys are strings
                skipWhitespace();
                if (next() != ':') {                         // key : value separator
                    throw new IllegalArgumentException("Expected ':' at position " + (pos - 1));
                }
                Object value = parseValue();                 // value (recursive)
                map.put(key, value);                         // store the pair
                skipWhitespace();
                char c = next();                             // ',' = more pairs, '}' = done
                if (c == '}') return map;
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' at position " + (pos - 1));
                }
            }
        }

        /** array := [ value (, value)* ] */
        private List<Object> parseArray() {
            next(); // consume '['
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek() == ']') { next(); return list; }      // empty array []
            while (true) {                                   // items
                list.add(parseValue());                      // item (recursive)
                skipWhitespace();
                char c = next();                             // ',' = more items, ']' = done
                if (c == ']') return list;
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' at position " + (pos - 1));
                }
            }
        }

        /** string := " (char | escape)* " — handles all standard escapes. */
        private String parseString() {
            if (next() != '"') { // must open with a quote
                throw new IllegalArgumentException("Expected string at position " + (pos - 1));
            }
            StringBuilder sb = new StringBuilder();          // accumulate chars
            while (true) {
                char c = next();
                if (c == '"') return sb.toString();          // closing quote = done
                if (c == '\\') {                             // escape sequence
                    char esc = next();
                    switch (esc) {
                        case '"' -> sb.append('"');          // \" -> "
                        case '\\' -> sb.append('\\');        // \\ -> \
                        case '/' -> sb.append('/');          // \/ -> /
                        case 'n' -> sb.append('\n');         // \n -> newline
                        case 'r' -> sb.append('\r');         // \r -> CR
                        case 't' -> sb.append('\t');         // \t -> tab
                        case 'b' -> sb.append('\b');         // \b -> backspace
                        case 'f' -> sb.append('\f');         // \f -> form feed
                        case 'u' -> {                        // 4-hex-digit unicode escape
                            if (pos + 4 > src.length()) {
                                throw new IllegalArgumentException("Bad unicode escape.");
                            }
                            sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;                        // skip the 4 hex digits
                        }
                        default -> throw new IllegalArgumentException("Bad escape '\\" + esc + "'.");
                    }
                } else {
                    sb.append(c);                            // normal character
                }
            }
        }

        /** number := [-] digits [. digits] [e[-] digits] — Long or Double. */
        private Object parseNumber() {
            int start = pos;                     // remember where it began
            if (peek() == '-') pos++;            // optional minus sign
            // Consume everything that can legally appear in a JSON number.
            while (!atEnd() && "0123456789+-.eE".indexOf(src.charAt(pos)) >= 0) pos++;
            String token = src.substring(start, pos); // e.g. "42" or "62.5"
            try {
                if (token.contains(".") || token.contains("e") || token.contains("E")) {
                    return Double.parseDouble(token);    // fractional -> Double
                }
                return Long.parseLong(token);           // whole -> Long
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number '" + token + "' at position " + start);
            }
        }

        /** Consumes an exact keyword ("true"/"false"/"null"). */
        private void expect(String word) {
            if (!src.startsWith(word, pos)) {
                throw new IllegalArgumentException("Expected '" + word + "' at position " + pos);
            }
            pos += word.length();                // advance past the keyword
        }
    }
}
