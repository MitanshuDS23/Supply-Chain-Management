package com.example.common.security;

/**
 * Platform roles. A JWT carries one or more of these in its "roles" claim; Spring Security
 * sees them as authorities prefixed with "ROLE_".
 */
public final class Roles {
    public static final String ADMIN = "ADMIN";
    public static final String MANAGER = "MANAGER";
    public static final String PROCUREMENT_OFFICER = "PROCUREMENT_OFFICER";
    public static final String WAREHOUSE_STAFF = "WAREHOUSE_STAFF";
    public static final String DELIVERY_AGENT = "DELIVERY_AGENT";
    public static final String FINANCE = "FINANCE";
    public static final String SUPPLIER = "SUPPLIER";
    public static final String CUSTOMER = "CUSTOMER";
    /** Machine identity used for service-to-service calls (Feign, Kafka consumers). */
    public static final String SERVICE = "SERVICE";

    private Roles() {
    }
}
