package org.lazy.oss.sdk.internal;

import java.lang.reflect.Constructor;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Small dependency-free JSON reader/writer used by the SDK.
 * It intentionally supports only JSON values and Java records; the SDK does not
 * require Jackson (or any other JSON library) at runtime.
 */
public final class Json {
    private Json() {
    }

    public static Object parse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("JSON text is null");
        }
        Parser parser = new Parser(text);
        Object value = parser.value();
        parser.skip();
        if (!parser.end()) {
            throw new IllegalArgumentException("Unexpected JSON content at " + parser.pos);
        }
        return value;
    }

    public static String stringify(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object value) {
        if (value == null) {
            out.append("null");
        } else if (value instanceof String text) {
            quote(out, text);
        } else if (value instanceof Boolean || value instanceof Number) {
            out.append(value);
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                quote(out, String.valueOf(entry.getKey()));
                out.append(':');
                write(out, entry.getValue());
            }
            out.append('}');
        } else if (value instanceof Iterable<?> iterable) {
            out.append('[');
            boolean first = true;
            for (Object item : iterable) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                write(out, item);
            }
            out.append(']');
        } else if (value.getClass().isArray()) {
            out.append('[');
            int length = java.lang.reflect.Array.getLength(value);
            for (int i = 0; i < length; i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(out, java.lang.reflect.Array.get(value, i));
            }
            out.append(']');
        } else {
            quote(out, String.valueOf(value));
        }
    }

    private static void quote(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    public static Map<String, Object> map(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            return result;
        }
        return new LinkedHashMap<>();
    }

    public static List<Object> list(Object value) {
        if (value instanceof List<?> list) {
            return new ArrayList<>(list);
        }
        return new ArrayList<>();
    }

    public static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public static String snake(String name) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c) && i > 0) {
                out.append('_');
            }
            out.append(Character.toLowerCase(c));
        }
        return out.toString();
    }

    /**
     * Converts a parsed JSON tree into a Java record (or scalar) using snake_case
     * JSON keys and camelCase record component names.
     */
    public static <T> T bean(Object value, Class<T> type) {
        return type.cast(convert(value, type));
    }

    public static Object convert(Object value, Type targetType) {
        if (targetType instanceof ParameterizedType parameterized) {
            Type rawType = parameterized.getRawType();
            Type[] args = parameterized.getActualTypeArguments();
            if (rawType == List.class) {
                List<Object> result = new ArrayList<>();
                if (value instanceof List<?> list) {
                    for (Object item : list) {
                        result.add(convert(item, args[0]));
                    }
                }
                return result;
            }
            if (rawType == Map.class) {
                Map<String, Object> result = new LinkedHashMap<>();
                if (value instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        result.put(String.valueOf(entry.getKey()), convert(entry.getValue(), args[1]));
                    }
                }
                return result;
            }
            targetType = rawType;
        }
        if (!(targetType instanceof Class<?> type)) {
            return value;
        }
        if (value == null) {
            return defaultValue(type);
        }
        if (type == Object.class) {
            return value;
        }
        if (type == String.class) {
            return String.valueOf(value);
        }
        if (type == boolean.class || type == Boolean.class) {
            if (value instanceof Boolean bool) {
                return bool;
            }
            return Boolean.parseBoolean(String.valueOf(value));
        }
        if (type == long.class || type == Long.class) {
            return value instanceof Number number ? number.longValue() : Long.parseLong(String.valueOf(value));
        }
        if (type == int.class || type == Integer.class) {
            return value instanceof Number number ? number.intValue() : Integer.parseInt(String.valueOf(value));
        }
        if (type == double.class || type == Double.class) {
            return value instanceof Number number ? number.doubleValue() : Double.parseDouble(String.valueOf(value));
        }
        if (type == float.class || type == Float.class) {
            return value instanceof Number number ? number.floatValue() : Float.parseFloat(String.valueOf(value));
        }
        if (type == short.class || type == Short.class) {
            return value instanceof Number number ? number.shortValue() : Short.parseShort(String.valueOf(value));
        }
        if (type == byte.class || type == Byte.class) {
            return value instanceof Number number ? number.byteValue() : Byte.parseByte(String.valueOf(value));
        }
        if (type.isEnum() && value instanceof String text) {
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object enumValue = Enum.valueOf((Class<? extends Enum>) type, text);
            return enumValue;
        }
        if (type.isRecord()) {
            Map<String, Object> source = map(value);
            RecordComponent[] components = type.getRecordComponents();
            Class<?>[] parameterTypes = new Class<?>[components.length];
            Object[] arguments = new Object[components.length];
            for (int i = 0; i < components.length; i++) {
                RecordComponent component = components[i];
                parameterTypes[i] = component.getType();
                Object raw = source.get(component.getName());
                if (!source.containsKey(component.getName())) {
                    raw = source.get(snake(component.getName()));
                }
                arguments[i] = convert(raw, component.getGenericType());
            }
            try {
                Constructor<?> constructor = type.getDeclaredConstructor(parameterTypes);
                constructor.setAccessible(true);
                return constructor.newInstance(arguments);
            } catch (ReflectiveOperationException e) {
                throw new IllegalArgumentException("Cannot map JSON to record " + type.getName(), e);
            }
        }
        if (value instanceof Map<?, ?> && type == Map.class) {
            return map(value);
        }
        if (value instanceof List<?> && type == List.class) {
            return list(value);
        }
        return value;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == int.class || type == short.class || type == byte.class) {
            return type == int.class ? 0 : type == short.class ? (short) 0 : (byte) 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        return null;
    }

    private static final class Parser {
        private final String text;
        private int pos;

        private Parser(String text) {
            this.text = text;
        }

        private boolean end() {
            return pos >= text.length();
        }

        private void skip() {
            while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
                pos++;
            }
        }

        private Object value() {
            skip();
            if (end()) {
                throw new IllegalArgumentException("Unexpected end of JSON");
            }
            char c = text.charAt(pos);
            return switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default -> number();
            };
        }

        private Object literal(String expected, Object value) {
            if (!text.startsWith(expected, pos)) {
                throw new IllegalArgumentException("Invalid JSON literal at " + pos);
            }
            pos += expected.length();
            return value;
        }

        private Map<String, Object> object() {
            Map<String, Object> result = new LinkedHashMap<>();
            pos++;
            skip();
            if (!end() && text.charAt(pos) == '}') {
                pos++;
                return result;
            }
            while (true) {
                skip();
                if (end() || text.charAt(pos) != '"') {
                    throw new IllegalArgumentException("Expected object key at " + pos);
                }
                String key = string();
                skip();
                if (end() || text.charAt(pos) != ':') {
                    throw new IllegalArgumentException("Expected ':' at " + pos);
                }
                pos++;
                result.put(key, value());
                skip();
                if (end()) {
                    throw new IllegalArgumentException("Unterminated JSON object");
                }
                char c = text.charAt(pos++);
                if (c == '}') {
                    return result;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or '}' at " + (pos - 1));
                }
            }
        }

        private List<Object> array() {
            List<Object> result = new ArrayList<>();
            pos++;
            skip();
            if (!end() && text.charAt(pos) == ']') {
                pos++;
                return result;
            }
            while (true) {
                result.add(value());
                skip();
                if (end()) {
                    throw new IllegalArgumentException("Unterminated JSON array");
                }
                char c = text.charAt(pos++);
                if (c == ']') {
                    return result;
                }
                if (c != ',') {
                    throw new IllegalArgumentException("Expected ',' or ']' at " + (pos - 1));
                }
            }
        }

        private String string() {
            pos++;
            StringBuilder out = new StringBuilder();
            while (pos < text.length()) {
                char c = text.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (end()) {
                    throw new IllegalArgumentException("Unterminated escape");
                }
                char escaped = text.charAt(pos++);
                switch (escaped) {
                    case '"' -> out.append('"');
                    case '\\' -> out.append('\\');
                    case '/' -> out.append('/');
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (pos + 4 > text.length()) {
                            throw new IllegalArgumentException("Invalid unicode escape");
                        }
                        out.append((char) Integer.parseInt(text.substring(pos, pos + 4), 16));
                        pos += 4;
                    }
                    default -> throw new IllegalArgumentException("Invalid escape at " + (pos - 1));
                }
            }
            throw new IllegalArgumentException("Unterminated JSON string");
        }

        private Object number() {
            int start = pos;
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                    pos++;
                } else {
                    break;
                }
            }
            if (start == pos) {
                throw new IllegalArgumentException("Expected JSON value at " + pos);
            }
            String token = text.substring(start, pos);
            try {
                if (token.contains(".") || token.contains("e") || token.contains("E")) {
                    return Double.parseDouble(token);
                }
                return Long.parseLong(token);
            } catch (NumberFormatException e) {
                try {
                    return Double.parseDouble(token);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Invalid number: " + token, ex);
                }
            }
        }
    }
}
