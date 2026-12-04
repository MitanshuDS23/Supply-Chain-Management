package com.example.gateway.filter;

import com.example.common.security.AuthUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Runs first for every request: gives it an id (X-Request-Id: the caller's if valid, else a new one), passes the
 * id on to the service, returns it in the response and writes one access-log line at the end. Every service logs
 * the same id.
 */
public class CorrelationIdWebFilter implements WebFilter, Ordered {

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String REQUEST_ID_ATTR = CorrelationIdWebFilter.class.getName() + ".requestId";
    /** Path as sent by the client (before RewritePath / fallback forwarding). */
    public static final String ORIGINAL_PATH_ATTR = CorrelationIdWebFilter.class.getName() + ".originalPath";

    /** Own logger name, so the access log can be switched on or off by itself. */
    private static final Logger accessLog = LoggerFactory.getLogger("com.example.gateway.access");
    /** Caller ids must be short and harmless (no header or log injection). */
    private static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    private final ClientIpResolver clientIpResolver;

    public CorrelationIdWebFilter() {
        this(ClientIpResolver.trustingNobody());
    }

    public CorrelationIdWebFilter(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long start = System.nanoTime();
        String requestId = resolveRequestId(exchange.getRequest().getHeaders().getFirst(REQUEST_ID_HEADER));

        // The id goes on to the service as a header.
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(REQUEST_ID_HEADER, requestId))
                .build();
        ServerWebExchange newExchange = exchange.mutate().request(request).build();
        newExchange.getAttributes().put(REQUEST_ID_ATTR, requestId);
        newExchange.getAttributes().put(ORIGINAL_PATH_ATTR, exchange.getRequest().getPath().value());

        // The response gets the id now and again just before it is sent, in case the headers changed in between.
        newExchange.getResponse().getHeaders().set(REQUEST_ID_HEADER, requestId);
        newExchange.getResponse().beforeCommit(() -> {
            newExchange.getResponse().getHeaders().set(REQUEST_ID_HEADER, requestId);
            return Mono.empty();
        });
        // doFinally runs at the end: completed, failed or cancelled.
        return chain.filter(newExchange).doFinally(signal -> logAccess(newExchange, requestId, start, signal));
    }

    static String resolveRequestId(String incoming) {
        if (incoming != null && VALID_ID.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString();
    }

    private void logAccess(ServerWebExchange exchange, String requestId, long start, SignalType signal) {
        if (!accessLog.isInfoEnabled()) {
            return;
        }
        ServerHttpRequest request = exchange.getRequest();

        AuthUser user = exchange.getAttribute(JwtAuthenticationGlobalFilter.AUTH_USER_ATTR);
        String userName = "-";
        if (user != null) {
            userName = user.username();
        }

        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String routeId = "-";
        if (route != null) {
            routeId = route.getId();
        }

        String status = statusText(exchange, signal);

        // "client" is the real client IP; "proxy" is added when the request came through a trusted proxy.
        InetSocketAddress remote = request.getRemoteAddress();
        String peer = peerAddress(remote);
        String client = "-";
        if (remote != null) {
            client = clientIpResolver.resolve(request);
        }
        String proxyPart = "";
        if (!"-".equals(peer) && !peer.equals(client)) {
            proxyPart = " proxy=" + peer;
        }

        String cancelledPart = "";
        if (signal == SignalType.CANCEL && !exchange.getResponse().isCommitted()) {
            cancelledPart = " cancelled=true";
        }

        long durationMs = (System.nanoTime() - start) / 1_000_000;
        accessLog.info("method={} path={} status={} durationMs={} user={} requestId={} route={} client={}{}{}",
                request.getMethod(),
                request.getPath().value(),
                status,
                durationMs,
                userName,
                requestId,
                routeId,
                client,
                proxyPart,
                cancelledPart);
    }

    /** The status that was set; "200" when the request completed without one; "-" otherwise. */
    private static String statusText(ServerWebExchange exchange, SignalType signal) {
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        if (statusCode != null) {
            return String.valueOf(statusCode.value());
        }
        if (signal == SignalType.ON_COMPLETE) {
            return "200";
        }
        return "-";
    }

    /** The TCP peer's IP address, or "-". */
    private static String peerAddress(InetSocketAddress remote) {
        if (remote == null || remote.getAddress() == null) {
            return "-";
        }
        return remote.getAddress().getHostAddress();
    }
}
