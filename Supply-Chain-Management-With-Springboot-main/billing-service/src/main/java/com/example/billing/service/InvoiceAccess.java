package com.example.billing.service;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceType;
import com.example.common.security.AuthUser;
import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;
import com.example.common.web.ForbiddenException;

/**
 * Decides which invoices the caller may see:
 * <ul>
 * <li>finance users (ADMIN, SERVICE, MANAGER, FINANCE, the roles of Authz.FINANCE) see every invoice;</li>
 * <li>a CUSTOMER sees only SALES invoices whose partyId is their username;</li>
 * <li>a SUPPLIER sees only PURCHASE invoices whose partyId is the supplierId an administrator linked to the
 * account (see AuthUser#partyId); a supplier account that is not linked yet sees no invoice at all;</li>
 * <li>anybody else sees nothing.</li>
 * </ul>
 * Party ids are compared ignoring upper/lower case, as the database does in the list query, so the list and
 * the read of a single invoice always agree.
 */
final class InvoiceAccess {

    private InvoiceAccess() {
    }

    /** The invoices one caller may see: all of them, those of one party and type, or none. */
    record Scope(boolean all, InvoiceType type, String partyId) {

        static final Scope ALL = new Scope(true, null, null);
        static final Scope NONE = new Scope(false, null, null);

        /** True when the caller may see no invoice at all. */
        boolean none() {
            return !all && type == null;
        }

        /** True when the caller may see this invoice. */
        boolean permits(Invoice invoice) {
            if (all) {
                return true;
            }
            return type != null && type == invoice.getType() && partyId.equalsIgnoreCase(invoice.getPartyId());
        }
    }

    private static boolean isFinance() {
        return SecurityUtils.isPrivileged() || SecurityUtils.hasRole(Roles.FINANCE);
    }

    /** Works out the scope of the logged-in caller from their roles. */
    static Scope currentScope() {
        if (isFinance()) {
            return Scope.ALL;
        }
        AuthUser user = SecurityUtils.currentUser().orElse(null);
        if (user == null || !user.hasParty()) {
            return Scope.NONE;
        }
        // SUPPLIER is checked first because AuthUser#partyId also gives the SUPPLIER role precedence.
        if (user.hasRole(Roles.SUPPLIER)) {
            return new Scope(false, InvoiceType.PURCHASE, user.partyId());
        }
        if (user.hasRole(Roles.CUSTOMER)) {
            return new Scope(false, InvoiceType.SALES, user.partyId());
        }
        return Scope.NONE;
    }

    /**
     * The caller's scope, or a 403 when the caller may see no invoice at all (for example a supplier account
     * that is not linked to a supplier record yet). Call it before any database lookup, so that such a caller
     * learns nothing about which invoice ids exist.
     */
    static Scope requireScope() {
        Scope scope = currentScope();
        if (!scope.none()) {
            return scope;
        }
        AuthUser user = SecurityUtils.currentUser().orElse(null);
        boolean unlinkedSupplier = user != null && user.hasRole(Roles.SUPPLIER) && !user.hasParty();
        if (unlinkedSupplier) {
            throw new ForbiddenException(
                    "Your supplier account is not linked to a supplier record yet; ask an administrator to link it");
        }
        throw new ForbiddenException("You do not have access to invoices");
    }

    /** 403 when the caller's scope does not cover this invoice. */
    static void requireVisible(Scope scope, Invoice invoice) {
        if (!scope.permits(invoice)) {
            throw new ForbiddenException("You do not have access to invoice " + invoice.getId());
        }
    }
}
