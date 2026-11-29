package com.example.gateway.web;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.reactive.error.DefaultErrorAttributes;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;

import java.util.Map;

/**
 * Errors made by the gateway itself (unknown route, a service that does not answer, ...) use the platform's
 * common error body {@code {timestamp,status,error,message,path}}. Internal details are never shown for 5xx.
 */
@Component
public class GatewayErrorAttributes extends DefaultErrorAttributes {

    @Override
    public Map<String, Object> getErrorAttributes(ServerRequest request, ErrorAttributeOptions options) {
        Map<String, Object> springError = super.getErrorAttributes(request,
                ErrorAttributeOptions.of(ErrorAttributeOptions.Include.MESSAGE));
        HttpStatus status = statusOf(springError.get("status"));
        String message = messageFor(status, request, springError.get("message"));
        return ErrorResponses.body(status, message, request.path());
    }

    /** The HTTP status Spring reports; 500 when it is missing or not a standard status. */
    private static HttpStatus statusOf(Object rawStatus) {
        if (rawStatus instanceof Integer code && HttpStatus.resolve(code) != null) {
            return HttpStatus.valueOf(code);
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private static String messageFor(HttpStatus status, ServerRequest request, Object springMessage) {
        switch (status) {
            case NOT_FOUND:
                return "No route found for " + request.method() + " " + request.path();
            case GATEWAY_TIMEOUT:
                return "The upstream service did not respond in time";
            case SERVICE_UNAVAILABLE:
            case BAD_GATEWAY:
                return "The upstream service is unavailable";
            case INTERNAL_SERVER_ERROR:
                return "Unexpected gateway error";
            default:
                break;
        }
        // Any other status: use Spring's message when it has a real one, otherwise the name of the status.
        boolean hasMessage = springMessage instanceof String text && !text.isBlank()
                && !"No message available".equals(text);
        return hasMessage ? (String) springMessage : status.getReasonPhrase();
    }
}
