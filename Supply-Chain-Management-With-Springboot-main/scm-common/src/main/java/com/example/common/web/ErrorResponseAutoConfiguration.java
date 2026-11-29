package com.example.common.web;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.core.StandardHost;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorMvcAutoConfiguration;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.error.ErrorAttributeOptions;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.boot.web.servlet.error.ErrorAttributes;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;

import java.util.Map;

/**
 * Errors raised outside a controller (no handler for the path, container-level rejections) use the same
 * JSON body as {@link GlobalExceptionHandler}: {@code {timestamp, status, error, message, path}}. Error bodies
 * are JSON whatever the request's Accept header says.
 *
 * <p>Loaded automatically in every servlet service, before Spring Boot's own error configuration, so the beans
 * below replace Boot's defaults.
 */
@AutoConfiguration(before = ErrorMvcAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ErrorResponseAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(ErrorAttributes.class)
    public DefaultErrorAttributes errorAttributes() {
        return new ScmErrorAttributes();
    }

    /**
     * Errors that reach {@code /error} (no handler for the path, errors raised by filters) are always answered
     * with the JSON body, whatever the Accept header says. Boot's BasicErrorController would render a
     * whitelabel HTML page for {@code text/html} and an empty body for other types.
     */
    @Bean
    @ConditionalOnMissingBean(ErrorController.class)
    public JsonErrorController jsonErrorController(ErrorAttributes errorAttributes) {
        return new JsonErrorController(errorAttributes);
    }

    /**
     * Tomcat customisations, applied only when Tomcat is the embedded server.
     * <ul>
     * <li>An encoded slash ({@code %2F}) is passed through, so Spring Security's firewall rejects it and the JSON
     * RequestRejectedHandler answers; Tomcat would otherwise answer with its own HTML 400.</li>
     * <li>Requests that Tomcat itself refuses before Spring sees them ({@code %5C}, {@code %00}, malformed
     * escapes, raw characters not allowed in a URL) get the JSON body from {@link JsonErrorReportValve}.</li>
     * </ul>
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.apache.catalina.startup.Tomcat")
    static class TomcatErrorConfiguration {

        @Bean
        WebServerFactoryCustomizer<TomcatServletWebServerFactory> tomcatJsonErrors() {
            return factory -> {
                factory.addConnectorCustomizers(connector -> connector.setEncodedSolidusHandling("passthrough"));
                // The context is already a child of the host when context customizers run.
                factory.addContextCustomizers(context -> {
                    if (context.getParent() instanceof StandardHost host) {
                        host.setErrorReportValveClass(JsonErrorReportValve.class.getName());
                    }
                });
            };
        }
    }

    /** Answers the {@code /error} path with the JSON error body. */
    @Controller
    @RequestMapping("${server.error.path:${error.path:/error}}")
    public static class JsonErrorController implements ErrorController {

        private final ErrorAttributes errorAttributes;

        public JsonErrorController(ErrorAttributes errorAttributes) {
            this.errorAttributes = errorAttributes;
        }

        @RequestMapping
        public ResponseEntity<Map<String, Object>> error(HttpServletRequest request) {
            Map<String, Object> body = errorAttributes.getErrorAttributes(new ServletWebRequest(request),
                    ErrorAttributeOptions.defaults());
            int status = statusOf(body);
            if (status == HttpStatus.NO_CONTENT.value()) {
                return ResponseEntity.noContent().build();
            }
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
        }
    }

    /** Replaces Spring Boot's error fields with the platform's error body and friendlier messages. */
    static class ScmErrorAttributes extends DefaultErrorAttributes {

        @Override
        public Map<String, Object> getErrorAttributes(WebRequest webRequest, ErrorAttributeOptions options) {
            Map<String, Object> springError = super.getErrorAttributes(webRequest,
                    ErrorAttributeOptions.of(ErrorAttributeOptions.Include.MESSAGE));
            int status = statusOf(springError);
            String reason = ErrorBody.reasonPhrase(status);
            String path = String.valueOf(springError.getOrDefault("path", ""));
            String method = webRequest instanceof ServletWebRequest servletRequest
                    ? servletRequest.getRequest().getMethod()
                    : "";
            String springMessage = springError.get("message") instanceof String text ? text : null;
            return ErrorBody.of(status, reason, messageFor(status, reason, springMessage, method, path), path);
        }

        private static String messageFor(int status, String reason, String springMessage, String method,
                String path) {
            if (status == 404) {
                return "No endpoint " + method + " " + path;
            }
            if (status >= 500) {
                return "Unexpected server error"; // never leak internal details
            }
            boolean noMessage = springMessage == null || springMessage.isBlank()
                    || "No message available".equals(springMessage);
            return noMessage ? reason : springMessage;
        }
    }

    /** The HTTP status in Spring's error attributes; 500 when it is missing. */
    private static int statusOf(Map<String, Object> errorAttributes) {
        return errorAttributes.get("status") instanceof Integer status ? status : 500;
    }
}
