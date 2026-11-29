package com.example.procurement.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;

/**
 * Helpers that describe a failed call to another service (a FeignException) in a few words, without passing
 * on the raw response body.
 */
final class DownstreamErrors {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private DownstreamErrors() {
    }

    /** HTTP status of the failed call, or -1 if no response was received (no connection, timeout). */
    static int status(RuntimeException e) {
        if (e instanceof FeignException feignError) {
            return feignError.status();
        }
        return -1;
    }

    /** The {@code message} field of the other service's error body, or else a short general description. */
    static String message(RuntimeException e) {
        if (e instanceof FeignException feignError) {
            String messageInBody = messageFieldOf(feignError.contentUTF8());
            if (messageInBody != null) {
                return messageInBody;
            }
            if (feignError.status() > 0) {
                return "HTTP " + feignError.status();
            }
            return "service unreachable";
        }
        return e.getClass().getSimpleName();
    }

    /** The "message" field of a JSON error body; null when the body is empty, is not JSON or has no message. */
    private static String messageFieldOf(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode json = MAPPER.readTree(body);
            if (json.hasNonNull("message")) {
                return json.get("message").asText();
            }
        } catch (Exception ignored) {
            // not JSON: the caller describes the error by its status instead
        }
        return null;
    }
}
