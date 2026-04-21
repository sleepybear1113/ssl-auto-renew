package cn.sleepybear.util.json;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tiny JSON parser/serializer to avoid pulling large dependencies into the fat jar.
 * <p>
 * Supported types:
 * - object: {@code Map<String, Object>}
 * - array: {@code List<Object>}
 * - string: {@code String}
 * - number: {@code BigDecimal}
 * - boolean: {@code Boolean}
 * - null: {@code null}
 * <p>
 * This is intentionally minimal but strict enough for cloud API responses.
 */
public final class Json {
    private Json() {
    }

    /**
     * 解析任意 JSON 值。
     *
     * @param json JSON 文本
     * @return 解析后的 Java 对象
     */
    public static Object parse(String json) {
        if (json == null) {
            throw new JsonParseException("JSON input is null", 0);
        }
        var p = new Parser(json);
        Object v = p.parseValue();
        p.skipWs();
        if (!p.eof()) {
            throw new JsonParseException("Trailing characters after JSON value", p.pos);
        }
        return v;
    }

    /**
     * 解析 JSON 对象。
     *
     * @param json JSON 文本
     * @return 对象映射
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String json) {
        Object v = parse(json);
        if (!(v instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("Expected JSON object");
        }
        return (Map<String, Object>) m;
    }

    /**
     * 将 Java 值序列化为 JSON 文本。
     *
     * @param value 待序列化对象
     * @return JSON 字符串
     */
    public static String stringify(Object value) {
        var sb = new StringBuilder(256);
        writeJson(sb, value);
        return sb.toString();
    }

    /**
     * 递归写出 JSON 内容。
     */
    private static void writeJson(StringBuilder sb, Object v) {
        switch (v) {
            case null -> {
                sb.append("null");
                return;
            }
            case String s -> {
                sb.append('"');
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    switch (c) {
                        case '"' -> sb.append("\\\"");
                        case '\\' -> sb.append("\\\\");
                        case '\b' -> sb.append("\\b");
                        case '\f' -> sb.append("\\f");
                        case '\n' -> sb.append("\\n");
                        case '\r' -> sb.append("\\r");
                        case '\t' -> sb.append("\\t");
                        default -> {
                            if (c < 0x20) {
                                sb.append("\\u");
                                sb.append(String.format("%04x", (int) c));
                            } else {
                                sb.append(c);
                            }
                        }
                    }
                }
                sb.append('"');
                return;
            }
            case Boolean b -> {
                sb.append(b);
                return;
            }
            case BigDecimal bd -> {
                sb.append(bd.toPlainString());
                return;
            }
            case Number n -> {
                sb.append(n);
                return;
            }
            case Map<?, ?> m -> {
                sb.append('{');
                boolean first = true;
                for (var e : m.entrySet()) {
                    Object k = e.getKey();
                    if (!(k instanceof String ks)) {
                        throw new IllegalArgumentException("JSON object key must be String");
                    }
                    if (!first) sb.append(',');
                    first = false;
                    writeJson(sb, ks);
                    sb.append(':');
                    writeJson(sb, e.getValue());
                }
                sb.append('}');
                return;
            }
            case List<?> list -> {
                sb.append('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append(',');
                    writeJson(sb, list.get(i));
                }
                sb.append(']');
                return;
            }
            default -> {
            }
        }
        throw new IllegalArgumentException("Unsupported JSON value type: " + v.getClass().getName());
    }

    /**
     * 轻量级 JSON 解析器。
     */
    private static final class Parser {
        private final String s;
        private final int n;
        private int pos;

        private Parser(String s) {
            this.s = s;
            this.n = s.length();
            this.pos = 0;
        }

        /**
         * @return 当前是否已读取到文本末尾
         */
        private boolean eof() {
            return pos >= n;
        }

        /**
         * 跳过空白字符。
         */
        private void skipWs() {
            while (!eof()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\n' || c == '\r' || c == '\t') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        /**
         * 解析单个 JSON 值。
         */
        private Object parseValue() {
            skipWs();
            if (eof()) {
                throw new JsonParseException("Unexpected end of input", pos);
            }
            char c = s.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> parseLiteral("true", Boolean.TRUE);
                case 'f' -> parseLiteral("false", Boolean.FALSE);
                case 'n' -> parseLiteral("null", null);
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        yield parseNumber();
                    }
                    throw new JsonParseException("Unexpected character: " + c, pos);
                }
            };
        }

        /**
         * 解析 JSON 字面量。
         */
        private Object parseLiteral(String lit, Object v) {
            if (pos + lit.length() > n) {
                throw new JsonParseException("Unexpected end of input", pos);
            }
            if (!s.regionMatches(pos, lit, 0, lit.length())) {
                throw new JsonParseException("Expected literal: " + lit, pos);
            }
            pos += lit.length();
            return v;
        }

        /**
         * 解析 JSON 对象。
         */
        private Map<String, Object> parseObject() {
            expect('{');
            skipWs();
            var m = new LinkedHashMap<String, Object>();
            if (tryConsume('}')) {
                return m;
            }
            while (true) {
                skipWs();
                if (peek() != '"') {
                    throw new JsonParseException("Expected string key", pos);
                }
                String key = parseString();
                skipWs();
                expect(':');
                Object val = parseValue();
                m.put(key, val);
                skipWs();
                if (tryConsume('}')) {
                    return m;
                }
                expect(',');
            }
        }

        /**
         * 解析 JSON 数组。
         */
        private List<Object> parseArray() {
            expect('[');
            skipWs();
            var list = new ArrayList<>();
            if (tryConsume(']')) {
                return list;
            }
            while (true) {
                Object v = parseValue();
                list.add(v);
                skipWs();
                if (tryConsume(']')) {
                    return list;
                }
                expect(',');
            }
        }

        /**
         * 解析 JSON 字符串。
         */
        private String parseString() {
            expect('"');
            var sb = new StringBuilder();
            while (!eof()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (eof()) {
                        throw new JsonParseException("Unterminated escape sequence", pos);
                    }
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"', '\\', '/' -> sb.append(e);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            if (pos + 4 > n) {
                                throw new JsonParseException("Invalid unicode escape", pos);
                            }
                            int code = parseHex4(pos);
                            pos += 4;
                            sb.append((char) code);
                        }
                        default -> throw new JsonParseException("Invalid escape character: " + e, pos - 1);
                    }
                } else {
                    if (c < 0x20) {
                        throw new JsonParseException("Control character in string", pos - 1);
                    }
                    sb.append(c);
                }
            }
            throw new JsonParseException("Unterminated string", pos);
        }

        /**
         * 解析 JSON 数字。
         */
        private BigDecimal parseNumber() {
            int start = pos;
            if (peek() == '-') pos++;
            if (eof()) throw new JsonParseException("Invalid number", start);

            if (peek() == '0') {
                pos++;
            } else {
                if (!isDigit(peek())) throw new JsonParseException("Invalid number", start);
                while (!eof() && isDigit(peek())) pos++;
            }
            if (!eof() && peek() == '.') {
                pos++;
                if (eof() || !isDigit(peek())) throw new JsonParseException("Invalid fraction", pos);
                while (!eof() && isDigit(peek())) pos++;
            }
            if (!eof()) {
                char c = peek();
                if (c == 'e' || c == 'E') {
                    pos++;
                    if (!eof() && (peek() == '+' || peek() == '-')) pos++;
                    if (eof() || !isDigit(peek())) throw new JsonParseException("Invalid exponent", pos);
                    while (!eof() && isDigit(peek())) pos++;
                }
            }
            String num = s.substring(start, pos);
            try {
                return new BigDecimal(num);
            } catch (NumberFormatException nfe) {
                throw new JsonParseException("Invalid number: " + num, start);
            }
        }

        /**
         * 判断字符是否为十进制数字。
         */
        private boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        /**
         * 查看当前位置字符但不移动游标。
         */
        private char peek() {
            if (eof()) return '\0';
            return s.charAt(pos);
        }

        /**
         * 若当前位置匹配指定字符则消费之。
         */
        private boolean tryConsume(char c) {
            if (!eof() && s.charAt(pos) == c) {
                pos++;
                return true;
            }
            return false;
        }

        /**
         * 断言当前位置为指定字符。
         */
        private void expect(char c) {
            if (eof()) {
                throw new JsonParseException("Expected '" + c + "' but reached end of input", pos);
            }
            char got = s.charAt(pos);
            if (got != c) {
                throw new JsonParseException("Expected '" + c + "' but got '" + got + "'", pos);
            }
            pos++;
        }

        /**
         * 解析 4 位十六进制 Unicode 转义。
         */
        private int parseHex4(int at) {
            int code = 0;
            for (int i = 0; i < 4; i++) {
                char c = s.charAt(at + i);
                int v;
                if (c >= '0' && c <= '9') v = c - '0';
                else if (c >= 'a' && c <= 'f') v = 10 + (c - 'a');
                else if (c >= 'A' && c <= 'F') v = 10 + (c - 'A');
                else throw new JsonParseException("Invalid hex digit in unicode escape: " + c, at + i);
                code = (code << 4) | v;
            }
            return code;
        }
    }
}
