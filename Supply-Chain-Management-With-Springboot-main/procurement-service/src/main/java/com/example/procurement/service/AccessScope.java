package com.example.procurement.service;

import com.example.common.security.AuthUser;
import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;

import java.util.List;
import java.util.Optional;

/**
 * Decides which purchase orders the caller may read. An account whose only relevant role is SUPPLIER sees
 * only the purchase orders of the supplier that an administrator linked to the account (JWT claim
 * "supplierId"). A supplier account that is not linked yet ({@link AuthUser#hasParty()} is false) sees no
 * purchase orders at all. Everybody else (staff roles, SERVICE) sees all of them.
 *
 * <p>Supplier ids are compared ignoring case, like the supplier_id filter in MySQL does.
 */
final class AccessScope {

    /** A caller with one of these roles sees everything, even when the account also has the SUPPLIER role. */
    private static final List<String> INTERNAL_ROLES = List.of(Roles.ADMIN, Roles.SERVICE, Roles.MANAGER,
            Roles.PROCUREMENT_OFFICER, Roles.WAREHOUSE_STAFF, Roles.FINANCE);

    private static final AccessScope UNRESTRICTED = new AccessScope(false, null);
    private static final AccessScope NOTHING = new AccessScope(true, null);

    /** True for a supplier account: it is limited to its own purchase orders. */
    private final boolean supplierScoped;
    /** The linked supplierId; null when unrestricted or when the supplier account is unlinked. */
    private final String supplierId;

    private AccessScope(boolean supplierScoped, String supplierId) {
        this.supplierScoped = supplierScoped;
        this.supplierId = supplierId;
    }

    /** The scope of the current caller. */
    static AccessScope current() {
        Optional<AuthUser> currentUser = SecurityUtils.currentUser();
        if (currentUser.isEmpty()) {
            return UNRESTRICTED;
        }
        AuthUser user = currentUser.get();
        if (!user.hasRole(Roles.SUPPLIER)) {
            return UNRESTRICTED;
        }
        boolean hasInternalRole = INTERNAL_ROLES.stream().anyMatch(user::hasRole);
        if (hasInternalRole) {
            return UNRESTRICTED;
        }
        if (!user.hasParty()) {
            return NOTHING;
        }
        return new AccessScope(true, user.partyId());
    }

    /** True if the caller may see every purchase order. */
    boolean unrestricted() {
        return !supplierScoped;
    }

    /** True for an unlinked supplier account: it sees no purchase orders. */
    boolean seesNothing() {
        return supplierScoped && supplierId == null;
    }

    /** The supplierId that a linked supplier account is limited to; empty if unrestricted or unlinked. */
    Optional<String> supplierId() {
        return Optional.ofNullable(supplierId);
    }

    /** True when the caller may see the purchase orders of the supplier {@code poSupplierId}. */
    boolean allows(String poSupplierId) {
        if (!supplierScoped) {
            return true;
        }
        return supplierId != null && supplierId.equalsIgnoreCase(poSupplierId);
    }
}
