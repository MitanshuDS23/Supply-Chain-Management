package com.example.common.web;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Error bodies are JSON whatever the Accept header says, including container-level rejections. */
class JsonErrorResponsesTest {

    @RestController
    static class Probe {
        @GetMapping("/secret")
        String secret() {
            throw new UnauthorizedException("Authentication required");
        }

        @GetMapping("/missing")
        String missing() {
            throw new ResourceNotFoundException("Thing 9 not found");
        }

        @GetMapping("/ok")
        Map<String, String> ok() {
            return Map.of("ok", "yes");
        }
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Probe())
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    @Test
    void apiErrorsKeepTheirStatusAndAreJsonForXmlAndHtmlClients() throws Exception {
        for (String accept : new String[] { "application/xml", "text/html", "text/plain" }) {
            mvc.perform(get("/secret").accept(accept))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.status").value(401))
                    .andExpect(jsonPath("$.message").value("Authentication required"));
            mvc.perform(get("/missing").accept(accept))
                    .andExpect(status().isNotFound())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                    .andExpect(jsonPath("$.status").value(404));
        }
    }

    @Test
    void aSuccessThatCannotBeRenderedForTheAcceptHeaderIsAJson406() throws Exception {
        mvc.perform(get("/ok").accept("application/xml"))
                .andExpect(status().isNotAcceptable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(406));
    }

    @Test
    void errorControllerAnswersJsonForAnyClient() {
        var controller = new ErrorResponseAutoConfiguration.JsonErrorController(
                new ErrorResponseAutoConfiguration.ScmErrorAttributes());
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/error");
        req.addHeader("Accept", "text/html");
        req.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 404);
        req.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/products/1/nope");
        ResponseEntity<Map<String, Object>> res = controller.error(req);
        assertThat(res.getStatusCode().value()).isEqualTo(404);
        assertThat(res.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        assertThat(res.getBody()).containsEntry("status", 404).containsEntry("path", "/products/1/nope");
        assertThat((String) res.getBody().get("message")).startsWith("No endpoint");
    }

    // ---- container-level rejections on a real embedded Tomcat ----

    private static WebServer server;

    @BeforeAll
    static void startTomcat() {
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
        new ErrorResponseAutoConfiguration.TomcatErrorConfiguration().tomcatJsonErrors().customize(factory);
        server = factory.getWebServer(ctx -> ctx.addServlet("ok", new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws java.io.IOException {
                resp.setContentType("text/plain");
                resp.getWriter().write("ok");
            }
        }).addMapping("/*"));
        server.start();
    }

    @AfterAll
    static void stopTomcat() {
        if (server != null) {
            server.stop();
        }
    }

    private static String raw(String target) throws Exception {
        try (Socket s = new Socket("127.0.0.1", server.getPort())) {
            s.setSoTimeout(5000);
            OutputStream out = s.getOutputStream();
            out.write(("GET " + target + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            InputStream in = s.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            in.transferTo(buf);
            return buf.toString(StandardCharsets.UTF_8);
        }
    }

    @Test
    void urlsTomcatRefusesGetTheJsonBody() throws Exception {
        for (String target : new String[] { "/x%5C2", "/x%00", "/a|b", "/a%zz", "/a{b}" }) {
            String res = raw(target);
            assertThat(res).as(target).startsWith("HTTP/1.1 400");
            assertThat(res.toLowerCase()).as(target).contains("content-type: application/json");
            assertThat(res).as(target).contains("\"message\":\"Malformed request URL\"");
        }
    }

    @Test
    void normalRequestsAreUntouched() throws Exception {
        String res = raw("/hello");
        assertThat(res).startsWith("HTTP/1.1 200");
        assertThat(res).endsWith("ok");
    }
}
