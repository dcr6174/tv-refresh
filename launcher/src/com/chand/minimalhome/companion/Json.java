package com.chand.minimalhome.companion;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal JSON: a streaming writer, and a reader for flat request objects only. */
final class Json {
    private Json() {}

    static final int MAX_KEYS = 16;
    static final int MAX_STRING = 512;

    /** Escapes a string, including characters that matter if JSON is ever embedded in HTML. */
    static String quote(String s) {
        StringBuilder out = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (c < 0x20 || c == '<' || c == '>' || c == '&' || c == '\'' || c == 0x2028 || c == 0x2029) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
            }
        }
        return out.append('"').toString();
    }

    static final class Writer {
        private final StringBuilder out = new StringBuilder();
        private final Deque<boolean[]> first = new ArrayDeque<>();
        private boolean afterName;

        private void comma() {
            if (afterName) { afterName = false; return; }
            if (!first.isEmpty()) {
                boolean[] f = first.peek();
                if (!f[0]) out.append(',');
                f[0] = false;
            }
        }

        Writer beginObject() { comma(); out.append('{'); first.push(new boolean[]{true}); return this; }
        Writer endObject() { first.pop(); out.append('}'); return this; }
        Writer beginArray() { comma(); out.append('['); first.push(new boolean[]{true}); return this; }
        Writer endArray() { first.pop(); out.append(']'); return this; }
        Writer name(String name) { comma(); out.append(quote(name)).append(':'); afterName = true; return this; }
        Writer value(String v) { comma(); out.append(v == null ? "null" : quote(v)); return this; }
        Writer value(boolean v) { comma(); out.append(v); return this; }
        Writer value(long v) { comma(); out.append(v); return this; }

        @Override public String toString() { return out.toString(); }
    }

    /**
     * Parses a flat JSON object whose values are strings, integers, booleans or null.
     * Nested objects, arrays and fractional numbers are rejected.
     */
    static Map<String, Object> parseFlatObject(String text) {
        Reader r = new Reader(text);
        Map<String, Object> result = new LinkedHashMap<>();
        r.skipSpace();
        r.expect('{');
        r.skipSpace();
        if (r.peek() == '}') { r.pos++; }
        else {
            while (true) {
                r.skipSpace();
                String key = r.string();
                if (result.containsKey(key)) throw new IllegalArgumentException("duplicate key");
                if (result.size() >= MAX_KEYS) throw new IllegalArgumentException("too many keys");
                r.skipSpace();
                r.expect(':');
                r.skipSpace();
                result.put(key, r.scalar());
                r.skipSpace();
                char c = r.next();
                if (c == '}') break;
                if (c != ',') throw new IllegalArgumentException("expected , or }");
            }
        }
        r.skipSpace();
        if (r.pos != text.length()) throw new IllegalArgumentException("trailing data");
        return result;
    }

    private static final class Reader {
        final String s;
        int pos;
        Reader(String s) { this.s = s; }

        char peek() { if (pos >= s.length()) throw new IllegalArgumentException("unexpected end"); return s.charAt(pos); }
        char next() { char c = peek(); pos++; return c; }
        void expect(char c) { if (next() != c) throw new IllegalArgumentException("expected " + c); }
        void skipSpace() { while (pos < s.length() && " \t\r\n".indexOf(s.charAt(pos)) >= 0) pos++; }

        Object scalar() {
            char c = peek();
            if (c == '"') return string();
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            if (c == '-' || (c >= '0' && c <= '9')) {
                int start = pos;
                if (c == '-') pos++;
                while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                String digits = s.substring(start, pos);
                if (digits.equals("-") || digits.length() > 10) throw new IllegalArgumentException("bad number");
                if (pos < s.length() && ".eE".indexOf(s.charAt(pos)) >= 0) throw new IllegalArgumentException("integers only");
                return Long.parseLong(digits);
            }
            throw new IllegalArgumentException("unsupported value");
        }

        String string() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (true) {
                char c = next();
                if (c == '"') break;
                if (c < 0x20) throw new IllegalArgumentException("control character");
                if (c == '\\') {
                    char e = next();
                    switch (e) {
                        case '"': out.append('"'); break;
                        case '\\': out.append('\\'); break;
                        case '/': out.append('/'); break;
                        case 'b': out.append('\b'); break;
                        case 'f': out.append('\f'); break;
                        case 'n': out.append('\n'); break;
                        case 'r': out.append('\r'); break;
                        case 't': out.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new IllegalArgumentException("bad escape");
                            try { out.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16)); }
                            catch (NumberFormatException ex) { throw new IllegalArgumentException("bad escape"); }
                            pos += 4;
                            break;
                        default: throw new IllegalArgumentException("bad escape");
                    }
                } else {
                    out.append(c);
                }
                if (out.length() > MAX_STRING) throw new IllegalArgumentException("string too long");
            }
            return out.toString();
        }
    }
}
