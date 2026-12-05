package dev.editbridge;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个极小的 JSON 解析器。
 * 为什么要自己写：不引入任何第三方库，插件体积保持几百 KB，离线也能编译。
 * 只解析，不负责序列化（输出 JSON 时直接拼字符串，够用）。
 */
final class MiniJson {

    private final String src;
    private int pos;

    private MiniJson(String src) {
        this.src = src;
    }

    /** 解析入口：对象 -> Map，数组 -> List，字符串 -> String，数字 -> Double，布尔 -> Boolean */
    static Object parse(String text) {
        try {
            MiniJson p = new MiniJson(text);
            p.skipWs();
            return p.readValue();
        } catch (Exception e) {
            return null;
        }
    }

    private void skipWs() {
        while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
            pos++;
        }
    }

    private Object readValue() {
        skipWs();
        if (pos >= src.length()) {
            return null;
        }
        char c = src.charAt(pos);
        switch (c) {
            case '{':
                return readObject();
            case '[':
                return readArray();
            case '"':
                return readString();
            case 't':
                pos += 4;
                return Boolean.TRUE;
            case 'f':
                pos += 5;
                return Boolean.FALSE;
            case 'n':
                pos += 4;
                return null;
            default:
                return readNumber();
        }
    }

    private Map<String, Object> readObject() {
        Map<String, Object> map = new LinkedHashMap<>();
        pos++; // 跳过 {
        skipWs();
        if (pos < src.length() && src.charAt(pos) == '}') {
            pos++;
            return map;
        }
        while (pos < src.length()) {
            skipWs();
            String key = readString();
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ':') {
                pos++;
            }
            Object value = readValue();
            map.put(key, value);
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ',') {
                pos++;
                continue;
            }
            if (pos < src.length() && src.charAt(pos) == '}') {
                pos++;
            }
            break;
        }
        return map;
    }

    private List<Object> readArray() {
        List<Object> list = new ArrayList<>();
        pos++; // 跳过 [
        skipWs();
        if (pos < src.length() && src.charAt(pos) == ']') {
            pos++;
            return list;
        }
        while (pos < src.length()) {
            list.add(readValue());
            skipWs();
            if (pos < src.length() && src.charAt(pos) == ',') {
                pos++;
                continue;
            }
            if (pos < src.length() && src.charAt(pos) == ']') {
                pos++;
            }
            break;
        }
        return list;
    }

    private String readString() {
        StringBuilder sb = new StringBuilder();
        if (pos < src.length() && src.charAt(pos) == '"') {
            pos++;
        }
        while (pos < src.length()) {
            char c = src.charAt(pos++);
            if (c == '"') {
                break;
            }
            if (c == '\\' && pos < src.length()) {
                char e = src.charAt(pos++);
                switch (e) {
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case 'b': sb.append('\b'); break;
                    case 'f': sb.append('\f'); break;
                    case 'u':
                        if (pos + 4 <= src.length()) {
                            sb.append((char) Integer.parseInt(src.substring(pos, pos + 4), 16));
                            pos += 4;
                        }
                        break;
                    default: sb.append(e);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private Double readNumber() {
        int start = pos;
        while (pos < src.length() && "+-0123456789.eE".indexOf(src.charAt(pos)) >= 0) {
            pos++;
        }
        try {
            return Double.parseDouble(src.substring(start, pos));
        } catch (Exception e) {
            return 0.0;
        }
    }

    // ---------- 取值辅助 ----------

    static String str(Object obj, String key, String def) {
        if (obj instanceof Map) {
            Object v = ((Map<?, ?>) obj).get(key);
            if (v instanceof String) {
                return (String) v;
            }
            if (v != null) {
                return String.valueOf(v);
            }
        }
        return def;
    }

    static boolean bool(Object obj, String key, boolean def) {
        if (obj instanceof Map) {
            Object v = ((Map<?, ?>) obj).get(key);
            if (v instanceof Boolean) {
                return (Boolean) v;
            }
            if (v instanceof String) {
                return Boolean.parseBoolean((String) v);
            }
        }
        return def;
    }

    static int integer(Object obj, String key, int def) {
        if (obj instanceof Map) {
            Object v = ((Map<?, ?>) obj).get(key);
            if (v instanceof Double) {
                return ((Double) v).intValue();
            }
            if (v instanceof String) {
                try {
                    return Integer.parseInt((String) v);
                } catch (Exception ignored) {
                }
            }
        }
        return def;
    }

    /** 把字符串转成合法的 JSON 字符串字面量（带引号） */
    static String quote(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.append('"').toString();
    }
}
