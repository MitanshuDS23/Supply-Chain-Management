package com.example.common.web;

import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Path;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns exceptions into the common JSON error body (see ErrorBody; validation errors add fieldErrors). Services
 * just throw, for example ResourceNotFoundException; the matching method here picks the status and message.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    /** Business errors thrown by the services: the exception carries its own HTTP status. */
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Map<String, Object>> handleApi(ApiException e, HttpServletRequest req) {
        return build(e.getStatus(), e.getMessage(), req, null);
    }

    /** 400: the request body failed @Valid; one message per invalid field. */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException e,
            HttpServletRequest req) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (FieldError fieldError : e.getBindingResult().getFieldErrors()) {
            fields.putIfAbsent(fieldError.getField(), fieldError.getDefaultMessage());
        }
        return build(HttpStatus.BAD_REQUEST, "Validation failed", req, fields);
    }

    /** 400: query or path parameter validation; one message per parameter, without Java method names. */
    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Map<String, Object>> handleConstraint(ConstraintViolationException e,
            HttpServletRequest req) {
        Map<String, String> fields = new LinkedHashMap<>();
        if (e.getConstraintViolations() != null) {
            for (ConstraintViolation<?> violation : e.getConstraintViolations()) {
                fields.putIfAbsent(parameterName(violation), violation.getMessage());
            }
        }
        return build(HttpStatus.BAD_REQUEST, "Validation failed", req, fields);
    }

    /** The last part of the violation's path, e.g. "pageSize" of "getAll.pageSize"; "value" if there is none. */
    private static String parameterName(ConstraintViolation<?> violation) {
        String name = null;
        for (Path.Node node : violation.getPropertyPath()) {
            name = node.getName();
        }
        return name == null ? "value" : name;
    }

    /** 415: the Content-Type of the request is not supported (the API reads JSON). */
    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMediaType(HttpMediaTypeNotSupportedException e,
            HttpServletRequest req) {
        String type = e.getContentType() == null ? "(none)" : e.getContentType().toString();
        return build(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Content-Type '" + type + "' is not supported; use application/json", req, null);
    }

    /** 406: the Accept header asks for something other than JSON. */
    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    public ResponseEntity<Map<String, Object>> handleNotAcceptable(HttpMediaTypeNotAcceptableException e,
            HttpServletRequest req) {
        return build(HttpStatus.NOT_ACCEPTABLE, "Only application/json responses are available", req, null);
    }

    /** 400: unreadable body, wrong parameter type, missing parameter, or any IllegalArgumentException. */
    @ExceptionHandler({ HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class, IllegalArgumentException.class })
    public ResponseEntity<Map<String, Object>> handleBadRequest(Exception e, HttpServletRequest req) {
        String message;
        if (e instanceof HttpMessageNotReadableException) {
            message = "Malformed or missing request body";
        } else {
            message = e.getMessage();
        }
        return build(HttpStatus.BAD_REQUEST, message, req, null);
    }

    /** 405: the path exists, but not for this HTTP method. */
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Map<String, Object>> handleMethod(HttpRequestMethodNotSupportedException e,
            HttpServletRequest req) {
        return build(HttpStatus.METHOD_NOT_ALLOWED, e.getMessage(), req, null);
    }

    /** Database constraint failures: bad input is a 400, a duplicate or still-referenced record is a 409. */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleIntegrity(DataIntegrityViolationException e,
            HttpServletRequest req) {
        log.warn("Data integrity violation on {}: {}", req.getRequestURI(), e.getMostSpecificCause().getMessage());
        if (isInvalidValue(e)) {
            return build(HttpStatus.BAD_REQUEST, "Invalid value for a field (out of range or too long)", req, null);
        }
        return build(HttpStatus.CONFLICT, "Request conflicts with existing data (duplicate or referenced record)",
                req, null);
    }

    /** SQLState class 22 = data exception (value too long, numeric or date out of range). */
    private static boolean isInvalidValue(DataIntegrityViolationException e) {
        if (e.getMostSpecificCause() instanceof SQLException sqlException) {
            String sqlState = sqlException.getSQLState();
            return sqlState != null && sqlState.startsWith("22");
        }
        return false;
    }

    /** Lock wait timeouts, deadlocks and optimistic-lock failures are retryable conflicts, not server errors. */
    @ExceptionHandler(ConcurrencyFailureException.class)
    public ResponseEntity<Map<String, Object>> handleConcurrency(ConcurrencyFailureException e,
            HttpServletRequest req) {
        log.warn("Concurrent modification on {} {}: {}", req.getMethod(), req.getRequestURI(),
                e.getMostSpecificCause().getMessage());
        return build(HttpStatus.CONFLICT, "The resource is being modified by another request; please retry", req,
                null);
    }

    /** 403: a @PreAuthorize rule refused the caller. */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleDenied(AccessDeniedException e, HttpServletRequest req) {
        return build(HttpStatus.FORBIDDEN, "You do not have permission to perform this action", req, null);
    }

    /** Everything else: Spring's own 4xx errors keep their status, anything unexpected is a 500. */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleOther(Exception e, HttpServletRequest req) {
        // standard Spring MVC exceptions (missing header, no handler, ...) carry their own 4xx status
        if (e instanceof ErrorResponse errorResponse) {
            int statusCode = errorResponse.getStatusCode().value();
            if (statusCode < 500) {
                HttpStatus status = HttpStatus.valueOf(statusCode);
                String message = errorResponse.getBody().getDetail();
                if (message == null) {
                    message = status.getReasonPhrase();
                }
                log.debug("{} on {} {}: {}", status.value(), req.getMethod(), req.getRequestURI(), e.getMessage());
                return build(status, message, req, null);
            }
        }
        log.error("Unhandled error on {} {}", req.getMethod(), req.getRequestURI(), e);
        return build(HttpStatus.INTERNAL_SERVER_ERROR, "Unexpected server error", req, null);
    }

    /** Errors of calls to other services (only registered when Feign is on the classpath). */
    @RestControllerAdvice
    @ConditionalOnClass(name = "feign.FeignException")
    public static class FeignErrors {

        /** A 4xx from the other service is passed on; anything else means that service is unavailable (503). */
        @ExceptionHandler(FeignException.class)
        public ResponseEntity<Map<String, Object>> handleFeign(FeignException e, HttpServletRequest req) {
            boolean clientError = e.status() >= 400 && e.status() < 500;
            HttpStatus status;
            if (clientError) {
                status = HttpStatus.valueOf(e.status());
            } else {
                status = HttpStatus.SERVICE_UNAVAILABLE;
            }
            String responseBody = e.contentUTF8();
            log.warn("Downstream call failed ({}): {}", e.status(), responseBody);

            String detail;
            if (responseBody == null || responseBody.isBlank()) {
                detail = e.getMessage();
            } else {
                detail = extractMessage(responseBody);
            }
            return build(status, "Downstream service error: " + detail, req, null);
        }

        /** The value of the "message" field of the other service's JSON error body, or the whole body. */
        private static String extractMessage(String body) {
            String field = "\"message\":\"";
            int fieldStart = body.indexOf(field);
            if (fieldStart < 0) {
                return body;
            }
            int start = fieldStart + field.length();
            int end = body.indexOf('"', start);
            return end > start ? body.substring(start, end) : body;
        }
    }

    static ResponseEntity<Map<String, Object>> build(HttpStatus status, String message, HttpServletRequest req,
            Map<String, String> fieldErrors) {
        Map<String, Object> body = ErrorBody.withRequestId(status.value(), status.getReasonPhrase(), message,
                req.getRequestURI());
        if (fieldErrors != null && !fieldErrors.isEmpty()) {
            body.put("fieldErrors", fieldErrors);
        }
        // A fixed Content-Type skips Accept negotiation: error bodies are always JSON, and an Accept header such
        // as application/xml or text/html can no longer turn a 4xx into a 500 (HttpMediaTypeNotAcceptable).
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
