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
 * Runs first for every request. It gives the request an id ({@code X-Request-Id}: the one the caller sent if
 * it is valid, otherwise a new one), passes the id on to the service, returns it in the response and writes
 * one access-log line when the request is finished. The same id appears in every service's log lines.
 */
public class CorrelationIdWebFilter implements WebFilter, Ordered {

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String REQUEST_ID_ATTR = CorrelationIdWebFilter.class.getName() + ".requestId";
    /** Path as sent by the client (before RewritePath / fallback forwarding). */
    public static final String ORIGINAL_PATH_ATTR = CorrelationIdWebFilter.class.getName() + ".originalPath";

    private static final Logger accessLog = LoggerFactory.getLogger("com.example.gateway.access");
    /** Accept caller ids only if they are short and harmless (no header/log injection). */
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

        // The request that is passed on carries the id as a header.
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(REQUEST_ID_HEADER, requestId))
                .build();
        ServerWebExchange newExchange = exchange.mutate().request(request).build();
        newExchange.getAttributes().put(REQUEST_ID_ATTR, requestId);
        newExchange.getAttributes().put(ORIGINAL_PATH_ATTR, exchange.getRequest().getPath().value());

        // The response carries the id too. It is set now and once more just before the response is sent,
        // so the client always gets this id whatever headers were added in between.
        newExchange.getResponse().getHeaders().set(REQUEST_ID_HEADER, requestId);
        newExchange.getResponse().beforeCommit(() -> {
            newExchange.getResponse().getHeaders().set(REQUEST_ID_HEADER, requestId);
            return Mono.empty();
        });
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
        Route route = exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);

        // Status: the one that was set; 200 when the request completed without one; "-" otherwise.
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        Object status;
        if (statusCode != null) {
            status = statusCode.value();
        } else {
            status = signal == SignalType.ON_COMPLETE ? 200 : "-";
        }

        // "client" is the real client IP; "proxy" is added when the request came through a trusted proxy.
        InetSocketAddress remote = request.getRemoteAddress();
        String peer = remote != null && remote.getAddress() != null ? remote.getAddress().getHostAddress() : "-";
        String client = remote != null ? clientIpResolver.resolve(request) : "-";
        boolean cameThroughProxy = !"-".equals(peer) && !peer.equals(client);
        boolean cancelled = signal == SignalType.CANCEL && !exchange.getResponse().isCommitted();

        accessLog.info("method={} path={} status={} durationMs={} user={} requestId={} route={} client={}{}{}",
                request.getMethod(),
                request.getPath().value(),
                status,
                (System.nanoTime() - start) / 1_000_000,
                user != null ? user.username() : "-",
                requestId,
                route != null ? route.getId() : "-",
                client,
                cameThroughProxy ? " proxy=" + peer : "",
                cancelled ? " cancelled=true" : "");
    }
}
