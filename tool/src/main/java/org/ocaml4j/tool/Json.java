package org.ocaml4j.tool;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal JSON for the LSP proxy: objects are LinkedHashMap, arrays ArrayList, numbers Long or
 * Double, plus String, Boolean and null.
 */
final class Json {
    private Json() {}

    static Object parse(String s) {
        int[] pos = {0};
        Object v = value(s, pos);
        ws(s, pos);
        if (pos[0] != s.length()) throw new IllegalArgumentException("trailing JSON at " + pos[0]);
        return v;
    }

    private static void ws(String s, int[] pos) {
        while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
    }

    private static Object value(String s, int[] pos) {
        ws(s, pos);
        char c = s.charAt(pos[0]);
        switch (c) {
            case '{' -> {
                pos[0]++;
                Map<String, Object> m = new LinkedHashMap<>();
                ws(s, pos);
                if (s.charAt(pos[0]) == '}') { pos[0]++; return m; }
                while (true) {
                    ws(s, pos);
                    String k = string(s, pos);
                    ws(s, pos);
                    pos[0]++; // ':'
                    m.put(k, value(s, pos));
                    ws(s, pos);
                    char d = s.charAt(pos[0]++);
                    if (d == '}') return m;
                }
            }
            case '[' -> {
                pos[0]++;
                List<Object> l = new ArrayList<>();
                ws(s, pos);
                if (s.charAt(pos[0]) == ']') { pos[0]++; return l; }
                while (true) {
                    l.add(value(s, pos));
                    ws(s, pos);
                    char d = s.charAt(pos[0]++);
                    if (d == ']') return l;
                }
            }
            case '"' -> { return string(s, pos); }
            case 't' -> { pos[0] += 4; return Boolean.TRUE; }
            case 'f' -> { pos[0] += 5; return Boolean.FALSE; }
            case 'n' -> { pos[0] += 4; return null; }
            default -> {
                int start = pos[0];
                while (pos[0] < s.length() && "+-0123456789.eE".indexOf(s.charAt(pos[0])) >= 0) pos[0]++;
                String n = s.substring(start, pos[0]);
                if (n.contains(".") || n.contains("e") || n.contains("E")) return Double.parseDouble(n);
                return Long.parseLong(n);
            }
        }
    }

    private static String string(String s, int[] pos) {
        StringBuilder sb = new StringBuilder();
        pos[0]++; // opening quote
        while (true) {
            char c = s.charAt(pos[0]++);
            if (c == '"') return sb.toString();
            if (c != '\\') {
                sb.append(c);
                continue;
            }
            char e = s.charAt(pos[0]++);
            switch (e) {
                case 'n' -> sb.append('\n');
                case 't' -> sb.append('\t');
                case 'r' -> sb.append('\r');
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'u' -> {
                    sb.append((char) Integer.parseInt(s.substring(pos[0], pos[0] + 4), 16));
                    pos[0] += 4;
                }
                default -> sb.append(e);
            }
        }
    }

    static String write(Object v) {
        StringBuilder sb = new StringBuilder();
        write(sb, v);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Object v) {
        if (v == null) {
            sb.append("null");
        } else if (v instanceof String s) {
            sb.append('"');
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> {
                        if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                        else sb.append(c);
                    }
                }
            }
            sb.append('"');
        } else if (v instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (var e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                write(sb, String.valueOf(e.getKey()));
                sb.append(':');
                write(sb, e.getValue());
            }
            sb.append('}');
        } else if (v instanceof List<?> l) {
            sb.append('[');
            for (int i = 0; i < l.size(); i++) {
                if (i > 0) sb.append(',');
                write(sb, l.get(i));
            }
            sb.append(']');
        } else {
            sb.append(v);
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> obj(Object v) {
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }

    @SuppressWarnings("unchecked")
    static List<Object> arr(Object v) {
        return v instanceof List<?> ? (List<Object>) v : null;
    }

    /** Nested field access: get(msg, "params", "textDocument", "uri"). */
    static Object get(Object v, String... path) {
        for (String k : path) {
            Map<String, Object> m = obj(v);
            if (m == null) return null;
            v = m.get(k);
        }
        return v;
    }
}
