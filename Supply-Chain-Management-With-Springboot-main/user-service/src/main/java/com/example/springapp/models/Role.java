package com.example.springapp.models;

import com.example.common.security.Roles;
import com.example.common.web.BadRequestException;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The roles of the platform (same names as in {@link Roles}). Stored in the database as text. */
public enum Role {
    ADMIN(Roles.ADMIN),
    MANAGER(Roles.MANAGER),
    PROCUREMENT_OFFICER(Roles.PROCUREMENT_OFFICER),
    WAREHOUSE_STAFF(Roles.WAREHOUSE_STAFF),
    DELIVERY_AGENT(Roles.DELIVERY_AGENT),
    FINANCE(Roles.FINANCE),
    SUPPLIER(Roles.SUPPLIER),
    CUSTOMER(Roles.CUSTOMER),
    /** Used by the services when they call each other; a user account can never have this role. */
    SERVICE(Roles.SERVICE);

    /** Roles anyone may choose when registering themselves. */
    public static final Set<Role> SELF_REGISTRATION = EnumSet.of(CUSTOMER, SUPPLIER);

    private final String authority;

    Role(String authority) {
        this.authority = authority;
    }

    /** The role name as it is written into the JWT ("roles" claim). */
    public String authority() {
        return authority;
    }

    /** The lower-case name stored in the old "type" column, kept for older clients. */
    public String legacyType() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean assignableToUsers() {
        return this != SERVICE;
    }

    /**
     * Reads a role name. Upper/lower case does not matter, and "-" or " " may be written instead of "_".
     *
     * @throws BadRequestException for unknown roles
     */
    public static Role parse(String value) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("Role is required");
        }
        try {
            return Role.valueOf(normalize(value));
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("Unknown role '" + value + "'. Allowed: " + assignableRoleNames());
        }
    }

    /** Reads a role that is going to be stored on a user account (SERVICE is rejected). */
    public static Role parseAssignable(String value) {
        Role role = parse(value);
        if (!role.assignableToUsers()) {
            throw new BadRequestException("Role SERVICE is reserved for internal service identities");
        }
        return role;
    }

    /** Maps a value of the old "type" column (data from before roles existed) to a role; CUSTOMER if unknown. */
    public static Role fromLegacyType(String type) {
        if (type == null || type.isBlank()) {
            return CUSTOMER;
        }
        return switch (normalize(type)) {
            case "ADMIN", "ADMINISTRATOR" -> ADMIN;
            case "MANAGER", "MANAGEMENT" -> MANAGER;
            case "PROCUREMENT", "PROCUREMENT_OFFICER", "PURCHASER" -> PROCUREMENT_OFFICER;
            case "WAREHOUSE", "WAREHOUSE_STAFF", "STAFF" -> WAREHOUSE_STAFF;
            case "DELIVERY", "DELIVERY_AGENT", "DELIVERYBOY", "DELIVERY_BOY", "DRIVER" -> DELIVERY_AGENT;
            case "FINANCE", "ACCOUNTANT" -> FINANCE;
            case "SUPPLIER", "PRODUCER", "VENDOR" -> SUPPLIER;
            default -> CUSTOMER;
        };
    }

    /** Upper case with "_" between the words: "procurement-officer" becomes "PROCUREMENT_OFFICER". */
    private static String normalize(String value) {
        return value.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }

    /** The names of all roles a user account can have, separated by commas (for the error message). */
    private static String assignableRoleNames() {
        List<String> names = new ArrayList<>();
        for (Role role : values()) {
            if (role.assignableToUsers()) {
                names.add(role.name());
            }
        }
        return String.join(", ", names);
    }
}
