package com.example.common.web;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void keepsTheGatewayRequestIdForLogsAndResponseThenClearsIt() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
        request.addHeader(RequestIdFilter.HEADER, "abc-123");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicReference<String> seenInChain = new AtomicReference<>();

        filter.doFilter(request, response, (req, res) -> seenInChain.set(MDC.get(RequestIdFilter.MDC_KEY)));

        assertThat(seenInChain.get()).isEqualTo("abc-123");
        assertThat(response.getHeader(RequestIdFilter.HEADER)).isEqualTo("abc-123");
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).as("MDC must not leak to the next request on this thread")
                .isNull();
    }

    @Test
    void generatesAnIdWhenMissingOrUnsafe() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/orders");
        request.addHeader(RequestIdFilter.HEADER, "bad id\r\nX-Injected: 1");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> { });

        assertThat(response.getHeader(RequestIdFilter.HEADER)).matches("[0-9a-f-]{36}");
        assertThat(RequestIdFilter.resolve(null)).matches("[0-9a-f-]{36}");
    }

    @Test
    void errorBodiesCarryTheRequestId() {
        HttpServletRequest request = new MockHttpServletRequest("GET", "/orders/1");
        MDC.put(RequestIdFilter.MDC_KEY, "trace-42");
        try {
            Map<String, Object> body = GlobalExceptionHandler.build(HttpStatus.NOT_FOUND, "Order 1 not found",
                    request, null).getBody();
            assertThat(body).containsEntry("requestId", "trace-42").containsEntry("path", "/orders/1");
        } finally {
            MDC.remove(RequestIdFilter.MDC_KEY);
        }
        Map<String, Object> outsideRequest = GlobalExceptionHandler.build(HttpStatus.NOT_FOUND, "x", request, null)
                .getBody();
        assertThat(outsideRequest).doesNotContainKey("requestId");
    }

    @Test
    void feignCallsForwardTheRequestId() {
        feign.RequestInterceptor interceptor = new RequestIdAutoConfiguration.FeignRequestIdConfiguration()
                .requestIdFeignInterceptor();
        feign.RequestTemplate inRequest = new feign.RequestTemplate();
        MDC.put(RequestIdFilter.MDC_KEY, "trace-7");
        try {
            interceptor.apply(inRequest);
        } finally {
            MDC.remove(RequestIdFilter.MDC_KEY);
        }
        assertThat(inRequest.headers().get(RequestIdFilter.HEADER)).containsExactly("trace-7");

        feign.RequestTemplate background = new feign.RequestTemplate(); // e.g. a Kafka listener: no request id
        interceptor.apply(background);
        assertThat(background.headers()).doesNotContainKey(RequestIdFilter.HEADER);
    }
}
