package com.example.gateway.web;

import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.reactive.error.DefaultErrorAttributes;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;

import java.util.Map;

/**
 * The gateway's own errors (unknown route, a service that does not answer, ...) use the common error body
 * {timestamp,status,error,message,path}. 500, 502, 503 and 504 get a fixed message, so no internal details leak.
 */
@Component
public class GatewayErrorAttributes extends DefaultErrorAttributes {

    @Override
    public Map<String, Object> getErrorAttributes(ServerRequest request, ErrorAttributeOptions options) {
        // options is ignored on purpose: the body always has the same five fields.
        Map<String, Object> springError = super.getErrorAttributes(request,
                ErrorAttributeOptions.of(ErrorAttributeOptions.Include.MESSAGE));
        HttpStatus status = statusOf(springError.get("status"));
        String message = messageFor(status, request, springError.get("message"));
        return ErrorResponses.body(status, message, request.path());
    }

    /** The HTTP status Spring reports; 500 when it is missing or not a standard status. */
    private static HttpStatus statusOf(Object rawStatus) {
        if (rawStatus instanceof Integer) {
            HttpStatus status = HttpStatus.resolve((Integer) rawStatus);
            if (status != null) {
                return status;
            }
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    private static String messageFor(HttpStatus status, ServerRequest request, Object springMessage) {
        switch (status) {
            case NOT_FOUND:
                return ErrorResponses.noRouteMessage(request.method(), request.path());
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
        // Other statuses: Spring's message if it has a real one, else the status name.
        if (springMessage instanceof String) {
            String text = (String) springMessage;
            if (!text.isBlank() && !"No message available".equals(text)) {
                return text;
            }
        }
        return status.getReasonPhrase();
    }
}
