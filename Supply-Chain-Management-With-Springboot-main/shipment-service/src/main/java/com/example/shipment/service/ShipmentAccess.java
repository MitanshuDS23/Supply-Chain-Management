package com.example.shipment.service;

import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;
import com.example.common.web.ForbiddenException;
import com.example.shipment.domain.Shipment;

/**
 * Decides who may see or change which shipment. ShipmentService uses these checks in addition to the
 * {@code @PreAuthorize} roles on the controller:
 * <ul>
 * <li>dispatchers (ADMIN, SERVICE, MANAGER, WAREHOUSE_STAFF) see every shipment, and only they create, assign
 * and cancel shipments;</li>
 * <li>a DELIVERY_AGENT sees only the shipments assigned to them, and may change the status of those;</li>
 * <li>a CUSTOMER sees only the shipments of their own orders;</li>
 * <li>tracking by number follows the same rules as reading a shipment. Every other role is refused.</li>
 * </ul>
 */
final class ShipmentAccess {

    private ShipmentAccess() {
    }

    /** True for ADMIN, SERVICE, MANAGER and WAREHOUSE_STAFF. */
    static boolean isDispatcher() {
        return SecurityUtils.isPrivileged() || SecurityUtils.hasRole(Roles.WAREHOUSE_STAFF);
    }

    /** Creating, assigning and cancelling shipments is dispatch work; anyone else gets a 403. */
    static void requireDispatcher(String action) {
        if (!isDispatcher()) {
            throw new ForbiddenException("Only dispatchers (warehouse staff and managers) can " + action);
        }
    }

    /** True for a dispatcher, for the delivery agent the shipment is assigned to and for the customer it is for. */
    static boolean canView(Shipment shipment) {
        if (isDispatcher()) {
            return true;
        }
        String user = SecurityUtils.currentUsername();
        boolean assignedAgent = SecurityUtils.hasRole(Roles.DELIVERY_AGENT) && shipment.isAssignedTo(user);
        boolean owningCustomer = SecurityUtils.hasRole(Roles.CUSTOMER) && shipment.belongsToCustomer(user);
        return assignedAgent || owningCustomer;
    }

    static void requireView(Shipment shipment) {
        if (!canView(shipment)) {
            throw new ForbiddenException("You do not have access to shipment " + shipment.getId());
        }
    }

    /** Status updates: dispatchers, or the delivery agent the shipment is assigned to. */
    static void requireOperate(Shipment shipment) {
        if (isDispatcher()) {
            return;
        }
        boolean assignedAgent = SecurityUtils.hasRole(Roles.DELIVERY_AGENT)
                && shipment.isAssignedTo(SecurityUtils.currentUsername());
        if (assignedAgent) {
            return;
        }
        throw new ForbiddenException("Shipment " + shipment.getId() + " is not assigned to you");
    }

    /** Tracking returns the full shipment (customer, address, agent), so it needs the same access as viewing. */
    static void requireTrack(Shipment shipment) {
        if (!canView(shipment)) {
            throw new ForbiddenException("You do not have access to shipment " + shipment.getTrackingNumber());
        }
    }
}
