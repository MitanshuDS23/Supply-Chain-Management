package com.example.springapp.service;

import com.example.common.web.ApiException;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import feign.FeignException;
import org.springframework.http.HttpStatus;

/**
 * Turns a failed call to another service (a FeignException) into the matching API error and keeps the
 * message that service sent.
 */
public final class DownstreamErrors {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int MAX_DETAIL = 300;

    private DownstreamErrors() {
    }

    /**
     * A 4xx answer keeps its status (400, 404, 409, ...) and the other service's message. Everything else
     * (5xx, timeout, no connection) becomes a 503.
     *
     * @param service    name of the other service, used in the 503 message
     * @param context    what was being done, e.g. "Cannot reserve stock for product 5"
     */
    public static ApiException translate(FeignException e, String service, String context) {
        int status = e.status();
        String detail = detail(e);
        String detailPart = "";
        if (detail != null) {
            detailPart = ": " + detail;
        }
        String message = context + detailPart;
        if (status == 400) {
            return new BadRequestException(message);
        }
        if (status == 404) {
            return new ResourceNotFoundException(message);
        }
        if (status == 409) {
            return new ConflictException(message);
        }
        if (status >= 400 && status < 500) {
            return new ApiException(HttpStatus.valueOf(status), message);
        }
        return new ServiceUnavailableException(context + ": " + service + " is unavailable");
    }

    /**
     * What the other service said about the error: the "message" field of its JSON error body, or else the
     * body itself (cut to {@link #MAX_DETAIL} characters). Null when the body is empty.
     */
    static String detail(FeignException e) {
        String body = e.contentUTF8();
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode json = MAPPER.readTree(body);
            JsonNode message = json.path("message");
            if (message.isTextual() && !message.asText().isBlank()) {
                return message.asText();
            }
        } catch (Exception ignored) {
            // not JSON - fall back to the raw body
        }
        if (body.length() > MAX_DETAIL) {
            return body.substring(0, MAX_DETAIL) + "...";
        }
        return body;
    }
}
