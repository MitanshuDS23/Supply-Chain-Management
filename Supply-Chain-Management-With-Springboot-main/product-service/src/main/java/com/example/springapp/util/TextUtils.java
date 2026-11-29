package com.example.springapp.util;

/** Small helpers for text coming from requests. */
public final class TextUtils {

    private TextUtils() {
    }

    /** Removes spaces around the text. Returns null when the text is null or empty. */
    public static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
