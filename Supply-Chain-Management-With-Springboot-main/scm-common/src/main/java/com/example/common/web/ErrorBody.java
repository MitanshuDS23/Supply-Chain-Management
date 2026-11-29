package com.example.common.web;

import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds the JSON error body that every service returns:
 * {@code {timestamp, status, error, message, path}}, plus {@code requestId} where one is known.
 * Kept in one place so that all error responses look the same.
 */
public final class ErrorBody {

    private ErrorBody() {
    }

    /** The five basic fields. */
    public static Map<String, Object> of(int status, String error, String message, String path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status);
        body.put("error", error);
        body.put("message", message);
        body.put("path", path);
        return body;
    }

    /**
     * The basic fields plus the id of the request being handled, if there is one. Search the service logs for
     * that id to find the cause of the error.
     */
    public static Map<String, Object> withRequestId(int status, String error, String message, String path) {
        Map<String, Object> body = of(status, error, message, path);
        String requestId = RequestIdFilter.current();
        if (requestId != null) {
            body.put("requestId", requestId);
        }
        return body;
    }

    /** The standard name of an HTTP status, e.g. 404 gives "Not Found"; "Error" for a non-standard code. */
    public static String reasonPhrase(int status) {
        HttpStatus httpStatus = HttpStatus.resolve(status);
        return httpStatus != null ? httpStatus.getReasonPhrase() : "Error";
    }
}
