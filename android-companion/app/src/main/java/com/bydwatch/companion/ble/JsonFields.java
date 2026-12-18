package com.bydwatch.companion.ble;

import org.json.JSONObject;

/**
 * Null-safe org.json field helpers replacing Gson's lenient primitive coercion.
 */
final class JsonFields {
    private JsonFields() {
    }

    static String optString(JSONObject json, String key) {
        if (json == null || key == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (value == null || value == JSONObject.NULL) return null;
        if (value instanceof String) return (String) value;
        return String.valueOf(value);
    }

    static String optStringFirst(JSONObject json, String... keys) {
        if (json == null || keys == null) return null;
        for (String key : keys) {
            String value = optString(json, key);
            if (value != null && !value.isEmpty()) return value;
        }
        return null;
    }

    static String optNonEmptyStringFirst(JSONObject json, String... keys) {
        return optStringFirst(json, keys);
    }

    static int optInt(JSONObject json, String key, int fallback) {
        if (json == null || key == null || !json.has(key) || json.isNull(key)) return fallback;
        Object value = json.opt(key);
        if (value instanceof Number) return ((Number) value).intValue();
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    static Integer optInteger(JSONObject json, String key) {
        if (json == null || key == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (value instanceof Number) return ((Number) value).intValue();
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static Long optLongObj(JSONObject json, String key) {
        if (json == null || key == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (value instanceof Number) return ((Number) value).longValue();
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    static Long optLongFirst(JSONObject json, String... keys) {
        if (json == null || keys == null) return null;
        for (String key : keys) {
            Long value = optLongObj(json, key);
            if (value != null) return value;
        }
        return null;
    }

    static Boolean optBooleanObj(JSONObject json, String key) {
        if (json == null || key == null || !json.has(key) || json.isNull(key)) return null;
        Object value = json.opt(key);
        if (value instanceof Boolean) return (Boolean) value;
        String text = String.valueOf(value).trim();
        if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
        return null;
    }
}
