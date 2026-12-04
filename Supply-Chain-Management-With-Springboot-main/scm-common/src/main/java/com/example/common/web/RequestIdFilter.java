package com.example.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request an id, so it can be followed through the logs of all services: the gateway's X-Request-Id,
 * or a new one if that is missing or unsafe. The id goes into the logging MDC ("requestId"), the response header
 * and error bodies, and Feign calls pass it on. To debug a failed request, search the logs for its requestId.
 */
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";
    /** Accept caller ids only if they are short and harmless (no header/log injection). */
    private static final Pattern VALID_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = resolve(request.getHeader(HEADER));
        MDC.put(MDC_KEY, requestId);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    static String resolve(String incoming) {
        boolean usable = incoming != null && VALID_ID.matcher(incoming).matches();
        if (usable) {
            return incoming;
        }
        return UUID.randomUUID().toString();
    }

    /** The current request's id, or null outside a request (for example in a Kafka listener). */
    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
