package com.example.notification.mapping;

import com.example.common.security.AuthUser;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/** Recipient addressing: a username, or "ROLE:&lt;ROLE&gt;" for every holder of a role. */
public final class Recipients {

    public static final String ROLE_PREFIX = "ROLE:";

    private Recipients() {
    }

    public static String role(String role) {
        return ROLE_PREFIX + role;
    }

    /**
     * Every recipient value whose notifications the authenticated user may see: the username, the party id
     * when the user has one (a SUPPLIER account that no administrator has linked to a supplier record has none,
     * see AuthUser#hasParty) and "ROLE:" + each role.
     */
    public static List<String> visibleTo(AuthUser user) {
        return visibleTo(user.username(), user.hasParty() ? user.partyId() : null, user.roles());
    }

    /** Every recipient value whose notifications the user may see: the username plus "ROLE:" + each role. */
    public static List<String> visibleTo(String username, Collection<String> roles) {
        return visibleTo(username, null, roles);
    }

    /**
     * As {@link #visibleTo(String, Collection)} plus the user's party id when it differs from the username
     * (a supplier login linked to supplier record SUP-1001 also sees notifications addressed to SUP-1001,
     * e.g. purchase invoices). The placeholder party id of an unlinked supplier account
     * ({@link AuthUser#UNLINKED_SUPPLIER}) is never a recipient.
     */
    public static List<String> visibleTo(String username, String partyId, Collection<String> roles) {
        List<String> recipients = new ArrayList<>();
        if (username != null && !username.isBlank()) {
            recipients.add(username);
        }
        if (partyId != null && !partyId.isBlank() && !AuthUser.UNLINKED_SUPPLIER.equals(partyId)
                && !partyId.equals(username)) {
            recipients.add(partyId);
        }
        if (roles != null) {
            for (String role : roles) {
                if (role != null && !role.isBlank()) {
                    recipients.add(role(role));
                }
            }
        }
        return recipients;
    }

    public static boolean isRoleRecipient(String recipient) {
        return recipient != null && recipient.startsWith(ROLE_PREFIX);
    }
}
