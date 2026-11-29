package com.example.springapp.util;

/** Small helpers for text coming from requests and configuration. */
public final class TextUtils {

    private TextUtils() {
    }

    /** True when the text is null, empty or only white space. */
    public static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** Removes spaces around the text. Returns null when the text is null or blank. */
    public static String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }
}
