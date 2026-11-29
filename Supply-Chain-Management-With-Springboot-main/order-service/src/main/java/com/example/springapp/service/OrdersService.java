package com.example.springapp.service;

import com.example.common.events.EventPublisher;
import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.client.ProductClient;
import com.example.springapp.client.ProductDTO;
import com.example.springapp.dto.CreateOrderRequest;
import com.example.springapp.dto.OrderItemRequest;
import com.example.springapp.dto.OrderResponse;
import com.example.springapp.events.OrderEvent;
import com.example.springapp.events.OrderEvent.OrderEventType;
import com.example.springapp.events.ShipmentEvent;
import com.example.springapp.models.OrderItem;
import com.example.springapp.models.OrderStatus;
import com.example.springapp.models.Orders;
import com.example.springapp.repositories.OrdersRepo;
import com.example.springapp.service.StockReservationService.Batch;
import com.example.springapp.service.StockReservationService.Line;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Business logic for orders: place, read, confirm, ship, deliver, cancel and delete.
 *
 * <p>Placing, cancelling and deleting an order also change stock in inventory-service. These three methods
 * use {@code TransactionTemplate} instead of {@code @Transactional} on purpose: the code itself decides where
 * the database transaction starts and ends, so it can react when a remote call or the commit fails and undo
 * ("void") the stock changes of that attempt. Placing an order also keeps its remote calls out of the
 * transaction.
 */
@Service
@Slf4j
public class OrdersService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "id");
    private static final int MAX_AGENT_ID_LENGTH = 100;

    private final OrdersRepo ordersRepo;
    private final ProductClient productClient;
    private final StockReservationService stock;
    private final CustomerVerifier customers;
    private final EventPublisher eventPublisher;
    /** Runs a piece of code in its own database transaction; the code around it can react when it fails. */
    private final TransactionTemplate transactionTemplate;
    private final String orderEventsTopic;

    public OrdersService(OrdersRepo ordersRepo, ProductClient productClient, StockReservationService stock,
            CustomerVerifier customers, EventPublisher eventPublisher, PlatformTransactionManager transactionManager,
            @Value("${kafka.topic.order-events}") String orderEventsTopic) {
        this.ordersRepo = ordersRepo;
        this.productClient = productClient;
        this.stock = stock;
        this.customers = customers;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.orderEventsTopic = orderEventsTopic;
    }

    // ------------------------------------------------------------------ create

    /**
     * Places an order. The calls to the other services come first and run without a database transaction:
     * a customer named by staff is checked (user-service), every line gets its name and price
     * (product-service) and the stock of all lines is reserved (inventory-service, all or nothing). Only then
     * is the order saved, in its own short transaction.
     *
     * <p>Whatever fails, nothing is saved and no stock stays reserved: 400 for an unknown product or
     * customer, 409 for too little stock or a product without an inventory record, 503 when another service
     * is unavailable.
     */
    public OrderResponse placeOrder(CreateOrderRequest request) {
        String actor = SecurityUtils.currentUsername();
        Map<Long, Integer> quantities = mergeLines(request.getItems());
        String customer = resolveCustomer(request.getCustomerid(), actor);
        List<OrderItem> items = priceLines(quantities);

        Batch reservation = stock.reserveAll(toLines(items));
        OrderResponse created;
        try {
            created = transactionTemplate.execute(status -> saveNewOrder(request, customer, items));
        } catch (RuntimeException e) {
            log.error("Saving the order failed after stock was reserved; voiding reservation {} ({} line(s))",
                    reservation.key(), reservation.lines().size(), e);
            stock.voidAll(reservation, "the order could not be saved");
            throw e;
        }
        log.info("Order {} placed by {} for customer {} ({} line(s), total {})", created.id(), actor, customer,
                created.items().size(), created.totalAmount());
        return created;
    }

    /** Runs inside the transaction of {@link #placeOrder}: saves the order and publishes the CREATED event. */
    private OrderResponse saveNewOrder(CreateOrderRequest request, String customer, List<OrderItem> items) {
        Orders order = new Orders();
        order.setCustomerid(customer);
        order.setStatus(OrderStatus.PLACED);
        order.setShippingAddress(trimToNull(request.getShippingAddress()));
        order.setNotes(trimToNull(request.getNotes()));
        BigDecimal totalAmount = BigDecimal.ZERO;
        for (OrderItem item : items) {
            order.addItem(item);
            totalAmount = totalAmount.add(item.getTotalPrice());
        }
        order.setTotalAmount(totalAmount);
        Orders saved = ordersRepo.save(order);
        publish(OrderEventType.CREATED, saved);
        return OrderResponse.from(saved);
    }

    /**
     * Decides whose order this is. A CUSTOMER always orders for themselves (their username, no remote call).
     * ADMIN/MANAGER/SERVICE may name another customer, which must be an existing, active CUSTOMER account in
     * user-service.
     */
    private String resolveCustomer(String requested, String actor) {
        String customer = trimToNull(requested);
        if (customer == null && SecurityUtils.hasRole(Roles.SERVICE)) {
            // a service has no customer identity of its own: it must say whom the order is for
            throw new BadRequestException("customerid is required when a service places an order");
        }
        if (customer == null || customer.equals(actor)) {
            return actor;
        }
        if (!OrderAccess.canOrderForOthers()) {
            log.warn("User {} tried to place an order for '{}'; using the caller instead", actor, customer);
            return actor;
        }
        return customers.requireActiveCustomer(customer);
    }

    /** Adds up the quantities of lines with the same productId. The products keep the order of the request. */
    static Map<Long, Integer> mergeLines(List<OrderItemRequest> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BadRequestException("An order needs at least one item");
        }
        Map<Long, Integer> quantities = new LinkedHashMap<>();
        for (OrderItemRequest line : lines) {
            boolean invalidLine = line == null || line.getProductId() == null || line.getQuantity() == null
                    || line.getQuantity() <= 0;
            if (invalidLine) {
                throw new BadRequestException("Every item needs a productId and a quantity greater than 0");
            }
            Integer quantitySoFar = quantities.get(line.getProductId());
            if (quantitySoFar == null) {
                quantities.put(line.getProductId(), line.getQuantity());
            } else {
                quantities.put(line.getProductId(), Math.addExact(quantitySoFar, line.getQuantity()));
            }
        }
        return quantities;
    }

    /**
     * Builds the order lines with the name and unit price from product-service (a price sent by the client
     * is never used). A product without a valid price cannot be ordered (409).
     */
    private List<OrderItem> priceLines(Map<Long, Integer> quantities) {
        List<OrderItem> items = new ArrayList<>(quantities.size());
        for (Map.Entry<Long, Integer> line : quantities.entrySet()) {
            Long productId = line.getKey();
            Integer quantity = line.getValue();
            ProductDTO product = loadProduct(productId);
            boolean hasValidPrice = product.getPrice() != null && product.getPrice().signum() > 0;
            if (!hasValidPrice) {
                throw new ConflictException("Product " + productId + " has no valid price and cannot be ordered");
            }
            items.add(OrderItem.of(productId, product.getName(), quantity, product.getPrice()));
        }
        return items;
    }

    /** Reads the product from product-service. A product it does not know is a client error (400). */
    private ProductDTO loadProduct(Long productId) {
        ProductDTO product;
        try {
            product = productClient.getProductById(productId);
        } catch (FeignException e) {
            if (e.status() == 404) {
                throw unknownProduct(productId);
            }
            throw DownstreamErrors.translate(e, "product-service", "Product " + productId + " could not be loaded");
        }
        if (product == null) {
            throw unknownProduct(productId);
        }
        return product;
    }

    // ------------------------------------------------------------------ read

    /** Staff get every order, anyone else only their own. */
    @Transactional(readOnly = true)
    public Page<OrderResponse> getOrders(int pageNo, int pageSize) {
        PageRequest page = Paging.of(pageNo, pageSize, NEWEST_FIRST);
        Page<Orders> orders;
        if (OrderAccess.isStaff()) {
            orders = ordersRepo.findAll(page);
        } else {
            orders = ordersRepo.findByCustomerid(SecurityUtils.currentUsername(), page);
        }
        return orders.map(OrderResponse::from);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getMyOrders() {
        return ordersRepo.findByCustomerid(SecurityUtils.currentUsername(), NEWEST_FIRST).stream()
                .map(OrderResponse::from).toList();
    }

    /** Staff get every order with this status, anyone else only their own. */
    @Transactional(readOnly = true)
    public List<OrderResponse> getOrdersByStatus(String rawStatus) {
        OrderStatus status = OrderStatus.parse(rawStatus);
        List<Orders> orders;
        if (OrderAccess.isStaff()) {
            orders = ordersRepo.findByStatus(status, NEWEST_FIRST);
        } else {
            orders = ordersRepo.findByStatusAndCustomerid(status, SecurityUtils.currentUsername(), NEWEST_FIRST);
        }
        return orders.stream().map(OrderResponse::from).toList();
    }

    /** Staff see every order; anyone else only their own (others' orders are reported as not found). */
    @Transactional(readOnly = true)
    public OrderResponse getOrder(Long id) {
        Orders order = ordersRepo.findById(id).orElseThrow(() -> notFound(id));
        boolean mayRead = OrderAccess.isStaff() || SecurityUtils.currentUsername().equals(order.getCustomerid());
        if (!mayRead) {
            throw notFound(id);
        }
        return OrderResponse.from(order);
    }

    // ------------------------------------------------------------------ lifecycle

    /** PLACED -> CONFIRMED. */
    @Transactional
    public OrderResponse acceptOrder(Long id) {
        Orders order = lockOrder(id);
        order.transitionTo(OrderStatus.CONFIRMED);
        publish(OrderEventType.CONFIRMED, order);
        log.info("Order {} confirmed by {}", id, SecurityUtils.currentUsername());
        return OrderResponse.from(order);
    }

    /** CONFIRMED -> SHIPPED, and remembers which delivery agent takes the order. */
    @Transactional
    public OrderResponse transferOrder(Long id, String deliveryAgentId) {
        String agent = trimToNull(deliveryAgentId);
        if (agent == null || agent.length() > MAX_AGENT_ID_LENGTH) {
            throw new BadRequestException("deliveryAgentId must be 1-" + MAX_AGENT_ID_LENGTH + " characters");
        }
        Orders order = lockOrder(id);
        order.transitionTo(OrderStatus.SHIPPED);
        order.setDeliveryboyid(agent);
        publish(OrderEventType.SHIPPED, order);
        log.info("Order {} shipped with delivery agent {} by {}", id, agent, SecurityUtils.currentUsername());
        return OrderResponse.from(order);
    }

    /** SHIPPED -> DELIVERED. A delivery agent may only do this for an order that is assigned to them (else 403). */
    @Transactional
    public OrderResponse deliverOrder(Long id) {
        Orders order = lockOrder(id);
        String caller = SecurityUtils.currentUsername();
        if (OrderAccess.isRestrictedDeliveryAgent() && !caller.equals(order.getDeliveryboyid())) {
            throw new ForbiddenException("Order " + id + " is not assigned to you");
        }
        order.transitionTo(OrderStatus.DELIVERED);
        publish(OrderEventType.DELIVERED, order);
        log.info("Order {} delivered (marked by {})", id, caller);
        return OrderResponse.from(order);
    }

    /**
     * Cancels an order and gives its stock back. The owner may cancel while the order is PLACED; ORDER_MANAGE
     * roles while it is PLACED or CONFIRMED. Once SHIPPED (or DELIVERED) an order can no longer be cancelled
     * (409).
     *
     * <p>The stock is given back inside the transaction, while the order row is locked and before the commit.
     * If anything fails after that (also the commit itself), every release of the attempt is voided again.
     */
    public OrderResponse cancelOrder(Long id) {
        String actor = SecurityUtils.currentUsername();
        Batch release = stock.newBatch(StockReservationService.CANCEL);
        OrderResponse cancelled;
        try {
            cancelled = transactionTemplate.execute(status -> cancelAndReleaseStock(id, actor, release));
        } catch (RuntimeException e) {
            undoReleases(id, release, e);
            throw e;
        }
        log.info("Order {} cancelled by {}; {} line(s) returned to stock", id, actor, release.confirmed());
        return cancelled;
    }

    /** Runs inside the transaction of {@link #cancelOrder}. */
    private OrderResponse cancelAndReleaseStock(Long id, String actor, Batch release) {
        Orders order = lockOrder(id);
        checkMayCancel(order, id, actor);
        order.transitionTo(OrderStatus.CANCELLED);
        stock.releaseAll(release, toLines(order.getItems()), "Order #" + id + " cancelled");
        publish(OrderEventType.CANCELLED, order);
        return OrderResponse.from(order);
    }

    /** Throws when the caller may not cancel this order: 404 for someone else's order, 409 for a wrong status. */
    private static void checkMayCancel(Orders order, Long id, String actor) {
        if (!OrderAccess.canManage()) {
            // not an ORDER_MANAGE role: only the owner may cancel, and only while the order is still PLACED
            if (!actor.equals(order.getCustomerid())) {
                throw notFound(id);
            }
            if (order.getStatus() != OrderStatus.PLACED) {
                throw new ConflictException("Order " + id + " is " + order.getStatus()
                        + "; customers can only cancel orders that are still PLACED");
            }
        }
        if (order.getStatus() == OrderStatus.SHIPPED || order.getStatus() == OrderStatus.DELIVERED) {
            throw new ConflictException("Order " + id + " is " + order.getStatus()
                    + " and can no longer be cancelled");
        }
    }

    /**
     * Deletes an order for good (ADMIN). An order that still holds stock (PLACED/CONFIRMED) gives it back
     * first and emits CANCELLED. Failures are handled as in {@link #cancelOrder}.
     */
    public String deleteOrder(Long id) {
        Batch release = stock.newBatch(StockReservationService.DELETE);
        String message;
        try {
            message = transactionTemplate.execute(status -> deleteAndReleaseStock(id, release));
        } catch (RuntimeException e) {
            undoReleases(id, release, e);
            throw e;
        }
        log.info("{} by {}", message, SecurityUtils.currentUsername());
        return message;
    }

    /** Runs inside the transaction of {@link #deleteOrder} and returns the message for the caller. */
    private String deleteAndReleaseStock(Long id, Batch release) {
        Orders order = lockOrder(id);
        boolean holdsStock = order.getStatus().holdsReservedStock();
        if (holdsStock) {
            stock.releaseAll(release, toLines(order.getItems()), "Order #" + id + " deleted");
            // the CANCELLED event must show the status CANCELLED, although the order is deleted right after
            order.setStatus(OrderStatus.CANCELLED);
            publish(OrderEventType.CANCELLED, order);
        }
        ordersRepo.delete(order);
        if (holdsStock) {
            return "Order " + id + " deleted and its stock released";
        }
        return "Order " + id + " deleted";
    }

    // ------------------------------------------------------------------ ship gate (internal)

    /**
     * Internal "ship gate": shipment-service calls it before it commits a DISPATCHED shipment. The order row
     * is locked, so this cannot run at the same time as a cancel. A CONFIRMED order moves to SHIPPED, with
     * the same effects as a DISPATCHED shipment event (SHIPPED order event; {@code deliveryAgentId}, when
     * given, becomes the delivery agent if the order has none). A SHIPPED or DELIVERED order is returned
     * unchanged, so the call may be repeated. Any other status is a 409.
     */
    @Transactional
    public OrderResponse shipOrder(Long id, String deliveryAgentId) {
        String agent = trimToNull(deliveryAgentId);
        if (agent != null && agent.length() > MAX_AGENT_ID_LENGTH) {
            throw new BadRequestException("deliveryAgentId must be at most " + MAX_AGENT_ID_LENGTH + " characters");
        }
        Orders order = lockOrder(id);
        OrderStatus current = order.getStatus();
        if (current == OrderStatus.SHIPPED || current == OrderStatus.DELIVERED) {
            log.debug("Ship gate: order {} is already {}; nothing to do", id, current);
            return OrderResponse.from(order);
        }
        if (current != OrderStatus.CONFIRMED) {
            throw new ConflictException("Order " + id + " is " + current + " and cannot be shipped");
        }
        order.transitionTo(OrderStatus.SHIPPED);
        setDeliveryAgentIfMissing(order, agent);
        publish(OrderEventType.SHIPPED, order);
        log.info("Order {} moved CONFIRMED -> SHIPPED through the ship gate (caller {})", id,
                SecurityUtils.currentUsername());
        return OrderResponse.from(order);
    }

    // ------------------------------------------------------------------ shipment-events

    /**
     * Follows the progress of the shipment: DISPATCHED / IN_TRANSIT / OUT_FOR_DELIVERY move a CONFIRMED order
     * to SHIPPED; DELIVERED moves a CONFIRMED or SHIPPED order to DELIVERED. Repeated or out-of-order events
     * and unknown orders are ignored, so the same event may arrive twice. In particular the DISPATCHED event
     * that follows the ship gate finds the order SHIPPED already and changes nothing.
     */
    @Transactional
    public void applyShipmentEvent(ShipmentEvent event) {
        if (event == null || event.getOrderId() == null) {
            return;
        }
        String type = event.getEventType();
        if (type == null) {
            type = event.getStatus();
        }
        OrderStatus target = shipmentTarget(type);
        if (target == null) {
            log.debug("Shipment event {} for order {} needs no order change", type, event.getOrderId());
            return;
        }
        Optional<Orders> found = ordersRepo.findByIdForUpdate(event.getOrderId());
        if (found.isEmpty()) {
            log.info("Ignoring shipment event {} for unknown order {}", type, event.getOrderId());
            return;
        }
        Orders order = found.get();
        OrderStatus current = order.getStatus();
        if (!shipmentEventApplies(current, target)) {
            log.debug("Shipment event {} ignored for order {} in status {}", type, order.getId(), current);
            return;
        }
        // setStatus, not transitionTo: a DELIVERED event may skip SHIPPED (CONFIRMED -> DELIVERED)
        order.setStatus(target);
        setDeliveryAgentIfMissing(order, trimToNull(event.getDeliveryAgentId()));
        OrderEventType eventType = target == OrderStatus.SHIPPED ? OrderEventType.SHIPPED : OrderEventType.DELIVERED;
        publish(eventType, order);
        log.info("Order {} moved {} -> {} from shipment event {}", order.getId(), current, target, type);
    }

    /** The order status a shipment event leads to, or null when that event does not change the order. */
    static OrderStatus shipmentTarget(String shipmentEventType) {
        if (shipmentEventType == null) {
            return null;
        }
        return switch (shipmentEventType.trim().toUpperCase(Locale.ROOT)) {
            case "DISPATCHED", "IN_TRANSIT", "OUT_FOR_DELIVERY" -> OrderStatus.SHIPPED;
            case "DELIVERED" -> OrderStatus.DELIVERED;
            default -> null;
        };
    }

    /** An order becomes SHIPPED only from CONFIRMED, and DELIVERED from CONFIRMED or SHIPPED. */
    private static boolean shipmentEventApplies(OrderStatus current, OrderStatus target) {
        if (target == OrderStatus.SHIPPED) {
            return current == OrderStatus.CONFIRMED;
        }
        return current == OrderStatus.CONFIRMED || current == OrderStatus.SHIPPED;
    }

    // ------------------------------------------------------------------ helpers

    /** Loads the order and locks its row until the transaction ends. 404 when it does not exist. */
    private Orders lockOrder(Long id) {
        return ordersRepo.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private void publish(OrderEventType type, Orders order) {
        eventPublisher.publish(orderEventsTopic, order.getId(), OrderEvent.of(type, order));
    }

    /** Voids every release of the attempt (does nothing if no stock call was made or it was voided already). */
    private void undoReleases(Long id, Batch release, RuntimeException cause) {
        if (release.started() && !release.voided()) {
            log.warn("Order {} change failed after returning stock ({}); voiding the release attempt {}",
                    id, cause.getMessage(), release.key());
        }
        stock.voidAll(release, "change of order #" + id + " failed");
    }

    /** The delivery agent of a shipment is taken over only when the order has none yet. */
    private static void setDeliveryAgentIfMissing(Orders order, String agent) {
        if (order.getDeliveryboyid() == null && agent != null) {
            order.setDeliveryboyid(agent);
        }
    }

    private static List<Line> toLines(List<OrderItem> items) {
        return items.stream().map(item -> new Line(item.getProductId(), item.getQuantity())).toList();
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Order " + id + " not found");
    }

    private static BadRequestException unknownProduct(Long productId) {
        return new BadRequestException("Unknown product: " + productId);
    }

    /** Removes spaces around the text. Returns null when the text is null or blank. */
    private static String trimToNull(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        return text.trim();
    }
}
