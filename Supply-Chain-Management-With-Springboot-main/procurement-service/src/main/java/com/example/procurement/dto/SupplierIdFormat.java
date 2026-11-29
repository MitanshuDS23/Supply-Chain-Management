package com.example.procurement.dto;

/**
 * The rules for a supplier id, the same as in product-service (POST /suppliers): letters, digits, '.', '_'
 * and '-', at most 50 characters, and not "." or "..". An id that breaks these rules cannot belong to a
 * supplier: product-service never stores one, and the services' URL firewall rejects it in a path.
 * Whitespace around the id is allowed; the service trims it.
 */
final class SupplierIdFormat {

    /** A blank id passes this pattern: create rejects it with @NotBlank, update with a pattern of its own. */
    static final String REGEXP = "\\s*(?!\\.{1,2}\\s*$)[A-Za-z0-9._-]*\\s*";
    static final String MESSAGE =
            "supplierId may only contain letters, digits, '.', '_' and '-' and cannot be '.' or '..'";
    static final int MAX_LENGTH = 50;
    static final String MAX_LENGTH_MESSAGE = "supplierId must be at most 50 characters";

    private SupplierIdFormat() {
    }
}
