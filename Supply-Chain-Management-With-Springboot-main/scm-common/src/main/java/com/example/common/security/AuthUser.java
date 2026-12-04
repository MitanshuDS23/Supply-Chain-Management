package com.example.common.security;

import java.util.List;

/**
 * The caller of a request (a user or another service), read from its valid JWT. supplierId is the id of the
 * supplier record in product-service that a SUPPLIER account is linked to (token claim "supplierId").
 */
public record AuthUser(String username, String email, List<String> roles, String supplierId) {

    /**
     * Party id of a SUPPLIER account that no administrator has linked to a supplier record yet. It contains '~',
     * which user-service allows in no username and no supplierId, so such an account matches no stored data.
     */
    public static final String UNLINKED_SUPPLIER = "~unlinked-supplier~";

    public AuthUser(String username, String email, List<String> roles) {
        this(username, email, roles, null);
    }

    public boolean hasRole(String role) {
        return roles != null && roles.contains(role);
    }

    public boolean isPrivileged() {
        return hasRole(Roles.ADMIN) || hasRole(Roles.SERVICE) || hasRole(Roles.MANAGER);
    }

    /**
     * Who this user is in orders, shipments and invoices: the linked supplierId for a SUPPLIER account
     * (UNLINKED_SUPPLIER while it is not linked yet), the username for everybody else.
     */
    public String partyId() {
        if (!hasRole(Roles.SUPPLIER)) {
            return username;
        }
        boolean linked = supplierId != null && !supplierId.isBlank();
        if (linked) {
            return supplierId;
        }
        return UNLINKED_SUPPLIER;
    }

    /** False for a SUPPLIER account that is not linked to a supplier record yet. */
    public boolean hasParty() {
        return !UNLINKED_SUPPLIER.equals(partyId());
    }
}
