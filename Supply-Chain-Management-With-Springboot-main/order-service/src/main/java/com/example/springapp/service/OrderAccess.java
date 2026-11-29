package com.example.springapp.service;

import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;

import java.util.List;

/**
 * Role checks that decide which orders the caller may see or change. OrdersService uses them in addition to
 * the {@code @PreAuthorize} rules on the controller.
 */
public final class OrderAccess {

    /** The same roles as Authz.STAFF: every internal role sees all orders. */
    private static final List<String> STAFF = List.of(Roles.ADMIN, Roles.SERVICE, Roles.MANAGER,
            Roles.PROCUREMENT_OFFICER, Roles.WAREHOUSE_STAFF, Roles.DELIVERY_AGENT, Roles.FINANCE);

    /** The same roles as Authz.ORDER_MANAGE. */
    private static final List<String> MANAGE = List.of(Roles.ADMIN, Roles.SERVICE, Roles.MANAGER,
            Roles.WAREHOUSE_STAFF);

    private OrderAccess() {
    }

    /** True when the caller has a staff role and so may see every order, not only their own. */
    public static boolean isStaff() {
        return STAFF.stream().anyMatch(SecurityUtils::hasRole);
    }

    /** True when the caller may manage (for example cancel) the orders of any customer. */
    public static boolean canManage() {
        return MANAGE.stream().anyMatch(SecurityUtils::hasRole);
    }

    /** ADMIN / MANAGER / SERVICE may place an order for another customer. */
    public static boolean canOrderForOthers() {
        return SecurityUtils.isPrivileged();
    }

    /** A delivery agent without broader rights may only complete orders assigned to them. */
    public static boolean isRestrictedDeliveryAgent() {
        return SecurityUtils.hasRole(Roles.DELIVERY_AGENT) && !canManage();
    }
}
