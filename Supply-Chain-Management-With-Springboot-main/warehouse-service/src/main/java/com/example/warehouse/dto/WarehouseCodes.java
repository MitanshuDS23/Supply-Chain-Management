package com.example.warehouse.dto;

import java.util.Locale;

/** Warehouse codes are short identifiers such as WH-NORTH, stored upper-case. */
public final class WarehouseCodes {

    public static final String PATTERN = "^\\s*[A-Za-z0-9][A-Za-z0-9_-]{1,31}\\s*$";
    public static final String MESSAGE = "code must be 2-32 characters: letters, digits, '-' or '_'";

    private WarehouseCodes() {
    }

    public static String normalize(String code) {
        return code == null ? null : code.trim().toUpperCase(Locale.ROOT);
    }
}
