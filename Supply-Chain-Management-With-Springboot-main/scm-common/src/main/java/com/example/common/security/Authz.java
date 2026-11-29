package com.example.common.security;

/**
 * Reusable SpEL expressions for {@code @PreAuthorize}. ADMIN and SERVICE are allowed everywhere
 * so administrators and internal service calls are never locked out.
 *
 * <pre>
 * &#64;PreAuthorize(Authz.MANAGEMENT)
 * public Product create(...)
 * </pre>
 */
public final class Authz {
    private static final String BASE = "'ADMIN','SERVICE'";

    public static final String AUTHENTICATED = "isAuthenticated()";
    public static final String ADMIN = "hasAnyRole(" + BASE + ")";
    /** Internal endpoints meant for other services (SERVICE token); administrators may call them too. */
    public static final String INTERNAL = ADMIN;
    /** Human administrators only: SERVICE tokens are refused (e.g. user administration). */
    public static final String ADMIN_ONLY = "hasRole('ADMIN')";
    public static final String MANAGEMENT = "hasAnyRole(" + BASE + ",'MANAGER')";
    public static final String CATALOG_WRITE = "hasAnyRole(" + BASE + ",'MANAGER','PROCUREMENT_OFFICER')";
    public static final String INVENTORY_WRITE = "hasAnyRole(" + BASE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String PROCUREMENT = "hasAnyRole(" + BASE + ",'MANAGER','PROCUREMENT_OFFICER')";
    public static final String PROCUREMENT_READ = "hasAnyRole(" + BASE + ",'MANAGER','PROCUREMENT_OFFICER','WAREHOUSE_STAFF','FINANCE','SUPPLIER')";
    public static final String WAREHOUSE = "hasAnyRole(" + BASE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String LOGISTICS = "hasAnyRole(" + BASE + ",'MANAGER','WAREHOUSE_STAFF','DELIVERY_AGENT')";
    public static final String FINANCE = "hasAnyRole(" + BASE + ",'MANAGER','FINANCE')";
    public static final String ORDER_CREATE = "hasAnyRole(" + BASE + ",'MANAGER','CUSTOMER')";
    public static final String ORDER_MANAGE = "hasAnyRole(" + BASE + ",'MANAGER','WAREHOUSE_STAFF')";
    public static final String DELIVERY = "hasAnyRole(" + BASE + ",'MANAGER','DELIVERY_AGENT','WAREHOUSE_STAFF')";
    /** Staff = every internal employee role (not SUPPLIER / CUSTOMER). */
    public static final String STAFF = "hasAnyRole(" + BASE
            + ",'MANAGER','PROCUREMENT_OFFICER','WAREHOUSE_STAFF','DELIVERY_AGENT','FINANCE')";

    private Authz() {
    }
}
