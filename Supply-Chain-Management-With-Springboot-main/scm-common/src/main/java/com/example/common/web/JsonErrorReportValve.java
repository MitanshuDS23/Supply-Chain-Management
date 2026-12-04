package com.example.common.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ErrorReportValve;

import java.io.IOException;
import java.io.Writer;
import java.util.Map;

/**
 * Writes the common JSON error body instead of Tomcat's HTML error page, for errors that reach Tomcat with nothing
 * written yet: in practice URLs Tomcat rejects before Spring sees them (%5C, %00, a broken % escape, bad characters).
 */
public class JsonErrorReportValve extends ErrorReportValve {

    /** Tomcat creates this valve itself from its class name, so Spring cannot inject its ObjectMapper here. */
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    protected void report(Request request, Response response, Throwable throwable) {
        int status = response.getStatus();
        if (status < 400) {
            return; // not an error
        }
        if (response.getContentWritten() > 0) {
            return; // a body was already written, for example by Spring
        }
        // marks the error as reported; returns false if there is no error or it was reported already
        boolean firstToReport = response.setErrorReported();
        if (!firstToReport) {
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
