package com.example.springapp.dto;

/** Shared validation constants for user DTOs. */
public final class ValidationPatterns {

    /** Letters, digits, '.', '_' and '-' (no '@', so a login identifier is never ambiguous). */
    public static final String USERNAME = "^[A-Za-z0-9._-]+$";
    public static final String USERNAME_MESSAGE = "Username may only contain letters, digits, '.', '_' and '-'";

    /**
     * supplierId on POST /users and PUT /users/{id}. The same rule as for supplier ids in product-service: letters,
     * digits, '.', '_' and '-', but never "." or ".." (such an id could not be used in a URL path). The length (at
     * most 50) is checked by @Size. The empty string is allowed: it removes the link.
     */
    public static final String SUPPLIER_ID = "^(?!\\.{1,2}$)[A-Za-z0-9._-]*$";
    public static final String SUPPLIER_ID_MESSAGE =
            "supplierId may only contain letters, digits, '.', '_' and '-' and cannot be '.' or '..'";
    public static final String SUPPLIER_ID_SIZE_MESSAGE = "supplierId must be at most 50 characters";

    public static final int PASSWORD_MIN = 8;
    /** BCrypt only uses the first 72 bytes of a password. */
    public static final int PASSWORD_MAX = 72;
    public static final String PASSWORD_MESSAGE = "Password must be between 8 and 72 characters";

    private ValidationPatterns() {
    }
}
