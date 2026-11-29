package com.example.eurekaserver;

import com.netflix.discovery.shared.resolver.DefaultEndpoint;
import com.netflix.discovery.shared.transport.EurekaHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.netflix.eureka.http.RestTemplateTransportClientFactory;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** EUREKA_USERNAME / EUREKA_PASSWORD replace the defaults; reserved characters are percent-encoded in EUREKA_URL. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "EUREKA_USERNAME=registry", "EUREKA_PASSWORD=p@ss/w0rd#1" })
class EurekaServerCredentialsTest {

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;

    @Test
    void configuredCredentialsReplaceTheDefaults() {
        assertThat(rest.withBasicAuth("eureka", "eureka").getForEntity("/eureka/apps", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.withBasicAuth("registry", "p@ss/w0rd#1").getForEntity("/eureka/apps", String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void clientTransportDecodesPercentEncodedUserInfo() {
        RestTemplateTransportClientFactory factory = new RestTemplateTransportClientFactory();
        EurekaHttpClient client = factory.newClient(
                new DefaultEndpoint("http://registry:p%40ss%2Fw0rd%231@localhost:" + port + "/eureka/"));
        try {
            assertThat(client.register(EurekaServerSecurityTest.instance("CREDENTIALS-PROBE", "probe:1"))
                    .getStatusCode()).isEqualTo(204);
            assertThat(client.cancel("CREDENTIALS-PROBE", "probe:1").getStatusCode()).isEqualTo(200);
        } finally {
            client.shutdown();
        }
    }
}
