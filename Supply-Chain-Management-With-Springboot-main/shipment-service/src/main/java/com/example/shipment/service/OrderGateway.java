package com.example.shipment.service;

import com.example.common.web.ApiException;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderClient;
import com.example.shipment.client.OrderDto;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The calls from shipment-service to order-service (sent with a SERVICE token, see {@link OrderClient}) and
 * their error handling:
 * <ul>
 * <li>{@link #findOrder} / {@link #requireOrder} read the order that a shipment is created or cancelled for, or
 * that an order event names;</li>
 * <li>{@link #shipOrder} moves the order to SHIPPED before its shipment is dispatched, so the order can no
 * longer be cancelled.</li>
 * </ul>
 * When order-service cannot answer, the caller gets a 503 and changes nothing.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class OrderGateway {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** Finds the order status in order-service's 409 message, e.g. "Order 5 is CANCELLED and cannot be shipped". */
    private static final Pattern ORDER_STATUS = Pattern.compile("\\b(PLACED|CONFIRMED|SHIPPED|DELIVERED|CANCELLED)\\b");
    /** Body of the 503 that Spring Cloud LoadBalancer answers itself when no order-service instance is known. */
    static final String NO_INSTANCE = "Load balancer does not contain an instance";
    /** An error body that is not JSON is cut to this length before it goes into a log line or a message. */
    private static final int MAX_DETAIL = 200;
    /** How many nested causes of an exception are looked at. */
    private static final int MAX_CAUSE_DEPTH = 10;

    private final OrderClient client;

    /**
     * Reads the order (GET /orders/{id}).
     *
     * @return the order, or empty if order-service does not know it (404)
     * @throws ServiceUnavailableException 503 if order-service cannot answer
     */
    public Optional<OrderDto> findOrder(Long orderId) {
        OrderDto order;
        try {
            order = client.getOrder(orderId);
        } catch (FeignException.NotFound e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            log.warn("order-service lookup of order {} failed (status {}): {}", orderId, httpStatus(e),
                    e.getMessage());
            throw lookupUnavailable(orderId);
        }
        if (order == null) {
            log.warn("order-service answered the lookup of order {} without an order", orderId);
            throw lookupUnavailable(orderId);
        }
        return Optional.of(order);
    }

    /**
     * Reads the order and insists that it exists.
     *
     * @throws BadRequestException         400 if order-service does not know the order
     * @throws ServiceUnavailableException 503 if order-service cannot answer
     */
    public OrderDto requireOrder(Long orderId) {
        return findOrder(orderId).orElseThrow(() -> new BadRequestException("Unknown order " + orderId));
    }

    /**
     * Asks order-service to move the order to SHIPPED (PUT /orders/{id}/ship) and returns normally only when
     * order-service has shipped the order (now or earlier). {@code deliveryAgentId} becomes the order's delivery
     * agent if it has none yet.
     *
     * <p>When the call fails there are three cases:
     * <ul>
     * <li>order-service answered with a 4xx, so the order was not shipped: 409 or 404 becomes a 409 (the order
     * cannot be shipped), any other 4xx a 503;</li>
     * <li>the request never reached order-service (see {@link #neverSent}), so the order was not shipped: 503;</li>
     * <li>anything else (read timeout, 5xx, something unexpected): order-service may still have shipped the
     * order, for example after a long wait for a lock. The order is read back once to find out, see
     * {@link #settleUnknownOutcome}.</li>
     * </ul>
     * Trying a dispatch again is safe, because order-service answers 2xx for an order that is already SHIPPED.
     *
     * @throws ConflictException           409 if the order cannot be shipped
     * @throws ServiceUnavailableException 503 if the shipment must not be dispatched now (see above)
     */
    public void shipOrder(Long orderId, String deliveryAgentId) {
        RuntimeException failure;
        try {
            client.shipOrder(orderId, deliveryAgentId);
            return;
        } catch (RuntimeException e) {
            failure = e;
        }

        // first case: order-service answered with a 4xx
        if (failure instanceof FeignException answer && answer.status() >= 400 && answer.status() < 500) {
            throw shipRequestRefused(orderId, answer);
        }
        // second case: the request never reached order-service
        if (neverSent(failure)) {
            log.warn("Ship request for order {} did not reach order-service (status {}): {}", orderId,
                    httpStatus(failure), failure.getMessage());
            throw new ServiceUnavailableException("order-service is unavailable; the shipment was not dispatched."
                    + " Please retry");
        }
        // third case: it is unknown whether order-service shipped the order
        log.warn("Ship request for order {} has an unknown outcome (status {}): {}; reading the order back", orderId,
                httpStatus(failure), failure.getMessage());
        settleUnknownOutcome(orderId);
    }

    /**
     * Logs a ship request that order-service answered with a 4xx and returns the error for the caller. 409 (wrong
     * order status) and 404 (unknown order) mean that the order cannot be shipped: 409. Any other 4xx is
     * reported as a 503.
     */
    private static ApiException shipRequestRefused(Long orderId, FeignException answer) {
        int status = answer.status();
        String detail = detail(answer);
        if (status == 409 || status == 404) {
            log.info("order-service refused to ship order {} ({}): {}", orderId, status, detail);
            String state;
            if (status == 404) {
                state = "unknown";
            } else {
                state = orderState(detail);
            }
            return notDispatchable(orderId, state);
        }
        log.warn("order-service rejected the ship request for order {} ({}): {}", orderId, status, detail);
        return new ServiceUnavailableException("order-service rejected the ship request (status " + status
                + "); the shipment was not dispatched");
    }

    /**
     * Reads the order back once after a ship request with an unknown outcome and decides by its status:
     * SHIPPED or DELIVERED returns normally (the dispatch goes ahead); CONFIRMED is a 503 (try again); any other
     * status, or an order that no longer exists, is a 409. If the order cannot be read, the 503 says that the
     * order may already be SHIPPED.
     */
    private void settleUnknownOutcome(Long orderId) {
        OrderDto order;
        try {
            order = client.getOrder(orderId);
        } catch (FeignException.NotFound e) {
            log.warn("Order {} is unknown to order-service after a ship request with an unknown outcome", orderId);
            throw notDispatchable(orderId, "unknown");
        } catch (RuntimeException e) {
            log.warn("Reading order {} back failed (status {}): {}", orderId, httpStatus(e), e.getMessage());
            throw mayAlreadyBeShipped(orderId);
        }
        if (order == null || order.normalizedStatus().isEmpty()) {
            log.warn("order-service answered the read-back of order {} without a status", orderId);
            throw mayAlreadyBeShipped(orderId);
        }
        String state = order.normalizedStatus();
        if (order.isShippedOrDelivered()) {
            log.info("Order {} is {} after the ship request with an unknown outcome; the dispatch goes ahead",
                    orderId, state);
            return;
        }
        if (order.isConfirmed()) {
            throw new ServiceUnavailableException("Dispatch outcome unknown: order-service did not confirm the ship"
                    + " request and order " + orderId + " is still CONFIRMED; the shipment was not dispatched."
                    + " Please retry");
        }
        throw notDispatchable(orderId, state);
    }

    /**
     * True when it is certain that a failed request never reached order-service: the connection could not be
     * made (refused, timed out, unknown host, no route) or the load balancer had no order-service instance.
     * A read timeout, a reset connection or a 5xx answer from order-service itself does not count.
     */
    static boolean neverSent(Throwable e) {
        if (e instanceof FeignException feignError && feignError.status() == 503) {
            // only the 503 of the load balancer counts; a 503 of order-service itself has an unknown outcome
            String body = feignError.contentUTF8();
            return body != null && body.contains(NO_INSTANCE);
        }
        // the connection error can be wrapped, so the causes of the exception are checked too
        Throwable current = e;
        int depth = 0;
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            if (isConnectionError(current)) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    /** True for an error that happens while the connection is being made, before anything was sent. */
    private static boolean isConnectionError(Throwable error) {
        if (error instanceof ConnectException || error instanceof UnknownHostException
                || error instanceof NoRouteToHostException) {
            return true;
        }
        // a SocketTimeoutException is also thrown for a read timeout; only "connect timed out" counts here
        if (error instanceof SocketTimeoutException && error.getMessage() != null) {
            return error.getMessage().toLowerCase(Locale.ROOT).contains("connect timed out");
        }
        return false;
    }

    private static ConflictException notDispatchable(Long orderId, String state) {
        return new ConflictException("Order " + orderId + " is " + state + "; the shipment cannot be dispatched");
    }

    private static ServiceUnavailableException mayAlreadyBeShipped(Long orderId) {
        return new ServiceUnavailableException("Dispatch outcome unknown: order " + orderId + " may already be"
                + " SHIPPED, but order-service could not confirm it; the shipment was not dispatched."
                + " Retry the dispatch");
    }

    private static ServiceUnavailableException lookupUnavailable(Long orderId) {
        return new ServiceUnavailableException("order-service is unavailable; could not verify order " + orderId);
    }

    /**
     * The order status ("CANCELLED" etc.) found in order-service's error message. If the message names no
     * status, a readable text that still contains the message.
     */
    static String orderState(String detail) {
        if (detail == null) {
            return "not shippable";
        }
        Matcher statusInMessage = ORDER_STATUS.matcher(detail);
        if (statusInMessage.find()) {
            return statusInMessage.group(1);
        }
        return "not shippable (" + detail + ")";
    }

    /**
     * What order-service said about the error: the "message" field of its JSON error body, or else the body
     * itself (cut to {@link #MAX_DETAIL} characters). Null when the body is empty.
     */
    static String detail(FeignException e) {
        String body = e.contentUTF8();
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode message = MAPPER.readTree(body).path("message");
            if (message.isTextual() && !message.asText().isBlank()) {
                return message.asText();
            }
        } catch (Exception ignored) {
            // not JSON: fall back to the raw body
        }
        if (body.length() > MAX_DETAIL) {
            return body.substring(0, MAX_DETAIL) + "...";
        }
        return body;
    }

    /** The HTTP status of a failed call; -1 when the error is not a Feign error. */
    private static int httpStatus(RuntimeException e) {
        if (e instanceof FeignException feignError) {
            return feignError.status();
        }
        return -1;
    }
}
