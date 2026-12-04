package com.example.common.security;

/**
 * Access rules for @PreAuthorize, for example @PreAuthorize(Authz.MANAGEMENT) on a controller method. Every rule
 * except ADMIN_ONLY lets ADMIN and SERVICE in, so admins and other services are never locked out. Some areas have
 * the same roles today (WAREHOUSE = INVENTORY_WRITE = ORDER_MANAGE, CATALOG_WRITE = PROCUREMENT, LOGISTICS = DELIVERY).
 */
public final class Authz {
    private static final String ADMIN_AND_SERVICE = "'ADMIN','SERVICE'";

    public static final String AUTHENTICATED = "isAuthenticated()";
    /** Administrators and other services. For administrators only, use ADMIN_ONLY. */
    public static final String ADMIN = "hasAnyRole(" + ADMIN_AND_SERVICE + ")";
    /** Internal endpoints meant for other services (SERVICE token); administrators may call them too. */
    public static final String INTERNAL = ADMIN;
    /** Human administrators only: SERVICE tokens are refused (e.g. user administration). */
    public static final String ADMIN_ONLY = "hasRole('ADMIN')";
    public static final String MANAGEMENT = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER')";
    public static final String CATALOG_WRITE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','PROCUREMENT_OFFICER')";
    public static final String INVENTORY_WRITE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String PROCUREMENT = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','PROCUREMENT_OFFICER')";
    public static final String PROCUREMENT_READ = "hasAnyRole(" + ADMIN_AND_SERVICE
            + ",'MANAGER','PROCUREMENT_OFFICER','WAREHOUSE_STAFF','FINANCE','SUPPLIER')";
    public static final String WAREHOUSE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String LOGISTICS = "hasAnyRole(" + ADMIN_AND_SERVICE
            + ",'MANAGER','WAREHOUSE_STAFF','DELIVERY_AGENT')";
    public static final String FINANCE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','FINANCE')";
    public static final String ORDER_CREATE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','CUSTOMER')";
    public static final String ORDER_MANAGE = "hasAnyRole(" + ADMIN_AND_SERVICE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String DELIVERY = "hasAnyRole(" + ADMIN_AND_SERVICE
            + ",'MANAGER','DELIVERY_AGENT','WAREHOUSE_STAFF')";
    /** Staff = every internal employee role (not SUPPLIER / CUSTOMER). */
    public static final String STAFF = "hasAnyRole(" + ADMIN_AND_SERVICE
            + ",'MANAGER','PROCUREMENT_OFFICER','WAREHOUSE_STAFF','DELIVERY_AGENT','FINANCE')";

    private Authz() {
    }
}
