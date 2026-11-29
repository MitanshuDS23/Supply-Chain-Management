package com.example.common.security;

import java.util.List;

/**
 * The authenticated principal extracted from a validated JWT. {@code supplierId} links a SUPPLIER
 * account to its supplier record in product-service (claim "supplierId"); null for everybody else.
 */
public record AuthUser(String username, String email, List<String> roles, String supplierId) {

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
     * Party id of a SUPPLIER account that no administrator has linked to a supplier record yet. It can
     * never equal a stored party id (usernames and supplier ids cannot contain '~'), so such an account
     * sees no supplier data instead of whatever happens to match its self-chosen username.
     */
    public static final String UNLINKED_SUPPLIER = "~unlinked-supplier~";

    /**
     * The business party this user acts as: the linked supplierId for supplier accounts (or
     * {@link #UNLINKED_SUPPLIER} while unlinked), otherwise the username (customers are identified by
     * username in orders, shipments and invoices). Never null.
     */
    public String partyId() {
        if (hasRole(Roles.SUPPLIER)) {
            return supplierId != null && !supplierId.isBlank() ? supplierId : UNLINKED_SUPPLIER;
        }
        return username;
    }

    /** False for a SUPPLIER account that is not linked to a supplier record yet. */
    public boolean hasParty() {
        return !UNLINKED_SUPPLIER.equals(partyId());
    }
}
