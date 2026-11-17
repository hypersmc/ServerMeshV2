package com.servermesh.common.workstation;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Tiny key/value codec used for transient workstation GUI/action state.
 *
 * Workstation state is intentionally small and protocol-facing. Keeping it as a
 * simple semicolon-separated map lets older nodes ignore unknown keys while the
 * gateway and Paper adapter evolve new vanilla menu properties without adding a
 * new record field for every screen-specific value.
 */
public final class WorkstationDataCodec {
    private WorkstationDataCodec() {
    }

    public static Map<String, String> parse(String data) {
        Map<String, String> values = new LinkedHashMap<>();
        if (data == null || data.isBlank()) {
            return values;
        }
        for (String part : data.split(";")) {
            if (part == null || part.isBlank()) {
                continue;
            }
            int idx = part.indexOf('=');
            if (idx <= 0) {
                continue;
            }
            String key = normalizeKey(part.substring(0, idx));
            if (key.isBlank()) {
                continue;
            }
            values.put(key, decode(part.substring(idx + 1)));
        }
        return values;
    }

    public static String write(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            String key = normalizeKey(entry.getKey());
            if (key.isBlank()) {
                continue;
            }
            if (builder.length() > 0) {
                builder.append(';');
            }
            builder.append(key).append('=').append(encode(entry.getValue()));
        }
        return builder.length() == 0 ? null : builder.toString();
    }

    public static String put(String data, String key, String value) {
        Map<String, String> values = parse(data);
        String normalizedKey = normalizeKey(key);
        if (normalizedKey.isBlank()) {
            return write(values);
        }
        if (value == null) {
            values.remove(normalizedKey);
        } else {
            values.put(normalizedKey, value);
        }
        return write(values);
    }

    public static String putInt(String data, String key, int value) {
        return put(data, key, Integer.toString(value));
    }

    public static String get(String data, String key) {
        return parse(data).get(normalizeKey(key));
    }

    public static int getInt(String data, String key, int fallback) {
        String value = get(data, key);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String normalizeKey(String key) {
        if (key == null) {
            return "";
        }
        return key.trim().toLowerCase(Locale.ROOT).replace(';', '_').replace('=', '_');
    }

    private static String encode(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("%", "%25")
                .replace(";", "%3B")
                .replace("=", "%3D");
    }

    private static String decode(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("%3D", "=")
                .replace("%3B", ";")
                .replace("%25", "%");
    }
}
