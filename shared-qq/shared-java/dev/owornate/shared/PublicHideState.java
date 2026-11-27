package dev.owornate.shared;

import java.util.HashSet;
import java.util.Set;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Strict public provider state using the Android platform's org.json implementation. */
public final class PublicHideState {
    public static final String KEY = "owornate_hide_public.dev.owornate.hide";
    public static final String PUBLISHER = "dev.owornate.hide";

    public enum State { UNKNOWN, HIDDEN, SHOWN, UNAVAILABLE }

    private PublicHideState() {}

    public static State parse(String raw) {
        if (raw == null) return State.UNKNOWN;
        String text = raw;
        if (text.length() == 0 || "null".equals(text)) return State.UNKNOWN;
        try {
            // Android's JSONTokener accepts non-JSON syntax and overwrites duplicate keys.
            // Validate the wire format before either Android or desktop org.json sees it.
            if (!new WireObject(text).valid()) return State.UNKNOWN;
            JSONTokener tokener = new JSONTokener(text);
            Object parsed = tokener.nextValue();
            if (tokener.nextClean() != 0 || !(parsed instanceof JSONObject)) return State.UNKNOWN;
            JSONObject object = (JSONObject) parsed;
            if (!object.has("version") || !object.has("publisher") || !object.has("state")) {
                return State.UNKNOWN;
            }
            Object version = object.opt("version");
            if (!(version instanceof Integer) && !(version instanceof Long)) return State.UNKNOWN;
            if (((Number) version).longValue() != 1L) return State.UNKNOWN;
            if (!PUBLISHER.equals(object.opt("publisher"))) return State.UNKNOWN;
            Object state = object.opt("state");
            if ("hidden".equals(state)) return State.HIDDEN;
            if ("shown".equals(state)) return State.SHOWN;
            if ("unavailable".equals(state)) return State.UNAVAILABLE;
            return State.UNKNOWN;
        } catch (Exception invalid) {
            return State.UNKNOWN;
        }
    }

    /** Syntax-only guard for one public-state object; values are still read by org.json. */
    private static final class WireObject {
        final String text;
        int at;
        String version;

        WireObject(String text) {
            this.text = text;
        }

        boolean valid() {
            try {
                whitespace();
                object(0);
                whitespace();
                return at == text.length() && "1".equals(version);
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }

        void fail() {
            throw new IllegalArgumentException("invalid public-state JSON");
        }

        void whitespace() {
            while (at < text.length()) {
                char c = text.charAt(at);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') break;
                at++;
            }
        }

        boolean take(char wanted) {
            if (at < text.length() && text.charAt(at) == wanted) {
                at++;
                return true;
            }
            return false;
        }

        void require(char wanted) {
            if (!take(wanted)) fail();
        }

        void object(int depth) {
            if (depth > 64) fail();
            require('{');
            whitespace();
            Set<String> names = new HashSet<String>();
            if (take('}')) return;
            do {
                whitespace();
                String name = string();
                whitespace();
                require(':');
                whitespace();
                if (!names.add(name)) fail();
                int start = at;
                value(depth + 1);
                if (depth == 0 && "version".equals(name)) version = text.substring(start, at);
                whitespace();
                if (take('}')) return;
                require(',');
            } while (true);
        }

        void array(int depth) {
            if (depth > 64) fail();
            require('[');
            whitespace();
            if (take(']')) return;
            do {
                whitespace();
                value(depth + 1);
                whitespace();
                if (take(']')) return;
                require(',');
            } while (true);
        }

        String string() {
            require('"');
            StringBuilder value = new StringBuilder();
            while (at < text.length()) {
                char c = text.charAt(at++);
                if (c == '"') return value.toString();
                if (c < 0x20) fail();
                if (c == '\\') {
                    if (at == text.length()) fail();
                    c = text.charAt(at++);
                    switch (c) {
                        case '"':
                        case '\\':
                        case '/':
                            break;
                        case 'b':
                            c = '\b';
                            break;
                        case 'f':
                            c = '\f';
                            break;
                        case 'n':
                            c = '\n';
                            break;
                        case 'r':
                            c = '\r';
                            break;
                        case 't':
                            c = '\t';
                            break;
                        case 'u':
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                if (at == text.length()) fail();
                                char hex = text.charAt(at++);
                                int digit = hex >= '0' && hex <= '9' ? hex - '0'
                                        : hex >= 'a' && hex <= 'f' ? hex - 'a' + 10
                                        : hex >= 'A' && hex <= 'F' ? hex - 'A' + 10 : -1;
                                if (digit < 0) fail();
                                code = code * 16 + digit;
                            }
                            c = (char) code;
                            break;
                        default:
                            fail();
                    }
                }
                value.append(c);
            }
            fail();
            return "";
        }

        void value(int depth) {
            if (at == text.length()) fail();
            char c = text.charAt(at);
            if (c == '{') { object(depth); return; }
            if (c == '[') { array(depth); return; }
            if (c == '"') { string(); return; }
            for (String literal : new String[] { "true", "false", "null" }) {
                if (text.startsWith(literal, at)) {
                    at += literal.length();
                    return;
                }
            }
            int start = at;
            take('-');
            if (!take('0')) {
                if (at == text.length() || text.charAt(at) < '1' || text.charAt(at) > '9') fail();
                digits();
            }
            if (take('.')) {
                int before = at;
                digits();
                if (at == before) fail();
            }
            if (take('e') || take('E')) {
                if (!take('+')) take('-');
                int before = at;
                digits();
                if (at == before) fail();
            }
            if (start == at) fail();
        }

        void digits() {
            while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') at++;
        }
    }
}
