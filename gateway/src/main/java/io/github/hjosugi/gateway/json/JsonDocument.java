package io.github.hjosugi.gateway.json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Byte positions of every object member in a JSON text (RFC 8259).
 *
 * <p>The gateway must hand the upstream the bytes the client sent, minus one member. Parsing the body into a tree and
 * writing it back would change spacing, number formats and escapes, so this class only locates members and callers
 * cut or replace byte ranges of the original text.
 */
public final class JsonDocument {

    private static final int MAX_DEPTH = 500;

    /**
     * @param depth 1 for members of the root object
     * @param name member name with escapes resolved
     * @param nameStart position of the name's opening quote
     * @param valueStart first byte of the value
     * @param valueEnd position after the last byte of the value
     * @param commaBefore position of the comma that separates this member from the previous one, or -1 for the
     * first member of its object
     * @param objectStart position of the enclosing object's opening brace
     * @param objectEnd position of the enclosing object's closing brace
     */
    public record Member(int depth, String name, int nameStart, int valueStart, int valueEnd, int commaBefore,
            int objectStart, int objectEnd) {
    }

    private final List<Member> members;

    private final boolean complete;

    private JsonDocument(List<Member> members, boolean complete) {
        this.members = List.copyOf(members);
        this.complete = complete;
    }

    /** False when the text ended or broke before the root value was closed. */
    public boolean complete() {
        return complete;
    }

    /** All members in document order; a member appears before the members nested in its value. */
    public List<Member> members() {
        return members;
    }

    /** Returns the members of {@code json}, or empty when {@code json} is not one valid JSON text. */
    public static Optional<JsonDocument> parse(byte[] json) {
        Parser parser = new Parser(json);
        try {
            parser.parseText();
        }
        catch (InvalidJson ex) {
            return Optional.empty();
        }
        return Optional.of(new JsonDocument(parser.members, true));
    }

    /**
     * Reads as far as {@code json} is valid and returns the members seen up to that point. A member whose value
     * was still open when the text ended or broke reaches to the end of the text. This is for masking a body that
     * was cut for the log: a secret must be hidden even when its closing quote is missing.
     */
    public static JsonDocument parsePrefix(byte[] json) {
        Parser parser = new Parser(json);
        boolean complete = true;
        try {
            parser.parseText();
        }
        catch (InvalidJson ex) {
            complete = false;
            parser.members.replaceAll(member -> member.valueEnd() >= 0 ? member
                    : new Member(member.depth(), member.name(), member.nameStart(), member.valueStart(), json.length,
                            member.commaBefore(), member.objectStart(), member.objectEnd()));
        }
        return new JsonDocument(parser.members, complete);
    }

    private static final class InvalidJson extends RuntimeException {

        InvalidJson() {
            super(null, null, false, false);
        }
    }

    private static final class Parser {

        private final byte[] in;

        private final List<Member> members = new ArrayList<>();

        private int pos;

        Parser(byte[] in) {
            this.in = in;
        }

        void parseText() {
            if (in.length >= 3 && (in[0] & 0xff) == 0xef && (in[1] & 0xff) == 0xbb && (in[2] & 0xff) == 0xbf) {
                pos = 3; // byte order mark, which JSON parsers may ignore
            }
            skipWhitespace();
            value(0);
            skipWhitespace();
            if (pos != in.length) {
                throw new InvalidJson();
            }
        }

        private void value(int depth) {
            if (depth > MAX_DEPTH) {
                throw new InvalidJson();
            }
            switch (peek()) {
                case '{' -> object(depth);
                case '[' -> array(depth);
                case '"' -> string(null);
                case 't' -> literal("true");
                case 'f' -> literal("false");
                case 'n' -> literal("null");
                default -> number();
            }
        }

        private void object(int depth) {
            int objectStart = pos++;
            List<Integer> own = new ArrayList<>();
            skipWhitespace();
            if (peek() == '}') {
                pos++;
                return;
            }
            int commaBefore = -1;
            while (true) {
                if (peek() != '"') {
                    throw new InvalidJson();
                }
                int nameStart = pos;
                StringBuilder name = new StringBuilder();
                string(name);
                skipWhitespace();
                expect(':');
                skipWhitespace();
                int valueStart = pos;
                int index = members.size();
                // Added before its value is read, so that a member precedes the members nested in its value and a
                // value that never closes is still known. The end is filled in once the value has been read.
                members.add(new Member(depth + 1, name.toString(), nameStart, valueStart, -1, commaBefore,
                        objectStart, -1));
                value(depth + 1);
                members.set(index, new Member(depth + 1, name.toString(), nameStart, valueStart, pos, commaBefore,
                        objectStart, -1));
                own.add(index);
                skipWhitespace();
                int next = peek();
                if (next == ',') {
                    commaBefore = pos++;
                    skipWhitespace();
                }
                else if (next == '}') {
                    break;
                }
                else {
                    throw new InvalidJson();
                }
            }
            int objectEnd = pos++;
            for (int index : own) {
                Member m = members.get(index);
                members.set(index, new Member(m.depth(), m.name(), m.nameStart(), m.valueStart(), m.valueEnd(),
                        m.commaBefore(), objectStart, objectEnd));
            }
        }

        private void array(int depth) {
            pos++;
            skipWhitespace();
            if (peek() == ']') {
                pos++;
                return;
            }
            while (true) {
                value(depth + 1);
                skipWhitespace();
                int next = peek();
                if (next == ',') {
                    pos++;
                    skipWhitespace();
                }
                else if (next == ']') {
                    pos++;
                    return;
                }
                else {
                    throw new InvalidJson();
                }
            }
        }

        /** Consumes a string. When {@code decoded} is given, appends the string's value to it. */
        private void string(StringBuilder decoded) {
            pos++;
            int runStart = pos;
            while (true) {
                if (pos >= in.length) {
                    throw new InvalidJson();
                }
                int b = in[pos] & 0xff;
                if (b == '"') {
                    appendRun(decoded, runStart, pos);
                    pos++;
                    return;
                }
                if (b < 0x20) {
                    throw new InvalidJson();
                }
                if (b != '\\') {
                    pos++;
                    continue;
                }
                appendRun(decoded, runStart, pos);
                pos++;
                if (pos >= in.length) {
                    throw new InvalidJson();
                }
                int escape = in[pos++] & 0xff;
                char unescaped = switch (escape) {
                    case '"' -> '"';
                    case '\\' -> '\\';
                    case '/' -> '/';
                    case 'b' -> '\b';
                    case 'f' -> '\f';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    case 'u' -> unicodeEscape();
                    default -> throw new InvalidJson();
                };
                if (decoded != null) {
                    decoded.append(unescaped);
                }
                runStart = pos;
            }
        }

        private void appendRun(StringBuilder decoded, int from, int to) {
            if (decoded != null && to > from) {
                decoded.append(new String(in, from, to - from, StandardCharsets.UTF_8));
            }
        }

        private char unicodeEscape() {
            if (pos + 4 > in.length) {
                throw new InvalidJson();
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                int digit = Character.digit(in[pos++] & 0xff, 16);
                if (digit < 0) {
                    throw new InvalidJson();
                }
                code = (code << 4) | digit;
            }
            return (char) code;
        }

        private void literal(String word) {
            for (int i = 0; i < word.length(); i++) {
                if (pos >= in.length || in[pos++] != word.charAt(i)) {
                    throw new InvalidJson();
                }
            }
        }

        private void number() {
            if (peek() == '-') {
                pos++;
            }
            int first = peek();
            if (first == '0') {
                pos++;
            }
            else if (first >= '1' && first <= '9') {
                digits();
            }
            else {
                throw new InvalidJson();
            }
            if (pos < in.length && in[pos] == '.') {
                pos++;
                digits();
            }
            if (pos < in.length && (in[pos] == 'e' || in[pos] == 'E')) {
                pos++;
                if (pos < in.length && (in[pos] == '+' || in[pos] == '-')) {
                    pos++;
                }
                digits();
            }
        }

        private void digits() {
            int start = pos;
            while (pos < in.length && in[pos] >= '0' && in[pos] <= '9') {
                pos++;
            }
            if (pos == start) {
                throw new InvalidJson();
            }
        }

        private void skipWhitespace() {
            while (pos < in.length) {
                byte b = in[pos];
                if (b != ' ' && b != '\t' && b != '\n' && b != '\r') {
                    return;
                }
                pos++;
            }
        }

        private void expect(char expected) {
            if (peek() != expected) {
                throw new InvalidJson();
            }
            pos++;
        }

        private int peek() {
            if (pos >= in.length) {
                throw new InvalidJson();
            }
            return in[pos] & 0xff;
        }
    }
}
