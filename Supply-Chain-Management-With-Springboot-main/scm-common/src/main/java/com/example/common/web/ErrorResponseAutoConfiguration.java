package com.example.common.web;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.apache.catalina.Context;
import org.apache.catalina.connector.Connector;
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
 * Errors raised outside a controller (no handler for the path, requests that Tomcat rejects) get the same JSON
 * body as in GlobalExceptionHandler, whatever the Accept header says. Loaded automatically in every servlet
 * service, before Spring Boot's own error configuration, so the beans below replace Boot's defaults.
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
     * Errors that reach /error (no handler for the path, errors raised by filters) always get the JSON body;
     * Spring Boot's own error controller would show a browser an HTML page.
     */
    @Bean
    @ConditionalOnMissingBean(ErrorController.class)
    public JsonErrorController jsonErrorController(ErrorAttributes errorAttributes) {
        return new JsonErrorController(errorAttributes);
    }

    /** Tomcat settings, used only when Tomcat is the embedded server. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.apache.catalina.startup.Tomcat")
    static class TomcatErrorConfiguration {

        @Bean
        WebServerFactoryCustomizer<TomcatServletWebServerFactory> tomcatJsonErrors() {
            return factory -> {
                factory.addConnectorCustomizers(connector -> passEncodedSlashToSpring(connector));
                factory.addContextCustomizers(context -> useJsonErrorValve(context));
            };
        }

        /**
         * An encoded slash (%2F) is passed on to Spring instead of being rejected by Tomcat, so Spring Security's
         * firewall rejects it and the JSON RequestRejectedHandler answers.
         */
        private static void passEncodedSlashToSpring(Connector connector) {
            connector.setEncodedSolidusHandling("passthrough");
        }

        /**
         * Requests that Tomcat refuses before Spring sees them (%5C, %00, broken % escapes, characters not allowed
         * in a URL) get the JSON body from JsonErrorReportValve.
         */
        private static void useJsonErrorValve(Context context) {
            // the context is already a child of the host when context customizers run
            if (context.getParent() instanceof StandardHost host) {
                host.setErrorReportValveClass(JsonErrorReportValve.class.getName());
            }
        }
    }

    /**
     * Answers the error path with the JSON error body. As in Spring Boot's own error controller, that path is
     * server.error.path, else error.path, else /error.
     */
    @Controller
    @RequestMapping("${server.error.path:${error.path:/error}}")
    @RequiredArgsConstructor
    public static class JsonErrorController implements ErrorController {

        private final ErrorAttributes errorAttributes;

        @RequestMapping
        public ResponseEntity<Map<String, Object>> error(HttpServletRequest request) {
            Map<String, Object> body = errorAttributes.getErrorAttributes(new ServletWebRequest(request),
                    ErrorAttributeOptions.defaults());
            int status = statusOf(body);
            // a 204 answer must not have a body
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
            // the options passed in are ignored: always ask for Spring's message, messageFor decides what is shown
            Map<String, Object> springError = super.getErrorAttributes(webRequest,
                    ErrorAttributeOptions.of(ErrorAttributeOptions.Include.MESSAGE));
            int status = statusOf(springError);
            String reason = ErrorBody.reasonPhrase(status);
            String path = String.valueOf(springError.getOrDefault("path", ""));

            String method = "";
            if (webRequest instanceof ServletWebRequest servletRequest) {
                method = servletRequest.getRequest().getMethod();
            }
            String springMessage = null;
            if (springError.get("message") instanceof String text) {
                springMessage = text;
            }
            String message = messageFor(status, reason, springMessage, method, path);
            return ErrorBody.of(status, reason, message, path);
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
            if (noMessage) {
                return reason;
            }
            return springMessage;
        }
    }

    /** The HTTP status in Spring's error attributes; 500 when it is missing. */
    private static int statusOf(Map<String, Object> errorAttributes) {
        if (errorAttributes.get("status") instanceof Integer status) {
            return status;
        }
        return 500;
    }
}
