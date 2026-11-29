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
 * Request correlation for every service. The API gateway assigns each request an {@code X-Request-Id}; this filter
 * takes it (or generates one when a service is called directly), puts it in the logging MDC under
 * {@value #MDC_KEY} so every log line of the request carries it, echoes it on the response, and lets
 * {@link GlobalExceptionHandler} add it to error bodies. Feign calls forward it downstream
 * ({@link RequestIdAutoConfiguration}).
 * <p>
 * To debug a failed request: take the {@code requestId} from the error response (or the browser's network tab)
 * and search every service log for it.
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
        return incoming != null && VALID_ID.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
    }

    /** The current request's id, or {@code null} outside a request (e.g. in a Kafka listener). */
    public static String current() {
        return MDC.get(MDC_KEY);
    }
}
