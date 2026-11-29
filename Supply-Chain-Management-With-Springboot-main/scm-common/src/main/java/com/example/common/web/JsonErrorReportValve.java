package com.example.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;

import java.io.IOException;
import java.io.Writer;
import java.util.Map;

/**
 * Host-level error report valve that writes the common JSON error body instead of Tomcat's HTML page.
 *
 * <p>It only answers errors that reach the container with nothing written yet. In practice these are
 * requests that Tomcat rejects before Spring sees them, for example a URL with {@code %5C}, {@code %00}, a
 * malformed {@code %} escape, or raw characters that are not allowed in a URL. Errors that Spring handles
 * (through {@link GlobalExceptionHandler} or the {@code /error} controller) already have a body, so this
 * valve leaves them alone.
 */
public class JsonErrorReportValve extends ErrorReportValve {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    protected void report(Request request, Response response, Throwable throwable) {
        int status = response.getStatus();
        boolean nothingToReport = status < 400 || response.getContentWritten() > 0 || !response.setErrorReported();
        if (nothingToReport) {
            return;
        }
        String reason = ErrorBody.reasonPhrase(status);
        Map<String, Object> body = ErrorBody.of(status, reason, messageFor(status, reason), pathOf(request));
        write(response, body);
    }

    private static String messageFor(int status, String reason) {
        if (status == 400) {
            return "Malformed request URL";
        }
        return status >= 500 ? "Unexpected server error" : reason;
    }

    /** The request path, or "" when Tomcat could not even parse it. */
    private static String pathOf(Request request) {
        try {
            String path = request.getRequestURI();
            return path == null ? "" : path;
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static void write(Response response, Map<String, Object> body) {
        try {
            try {
                response.setContentType("application/json");
                response.setCharacterEncoding("UTF-8");
            } catch (RuntimeException ignored) {
                // the response may already be committed; write what we can
            }
            Writer writer = response.getReporter();
            if (writer != null) {
                writer.write(JSON.writeValueAsString(body));
                response.finishResponse();
            }
        } catch (IOException | IllegalStateException ignored) {
            // the client went away or the response was committed in the meantime
        }
    }
}
