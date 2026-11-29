package com.example.eurekaserver;

import com.netflix.appinfo.DataCenterInfo;
import com.netflix.appinfo.InstanceInfo;
import com.netflix.appinfo.LeaseInfo;
import com.netflix.appinfo.MyDataCenterInfo;
import com.netflix.discovery.shared.resolver.DefaultEndpoint;
import com.netflix.discovery.shared.transport.EurekaHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.netflix.eureka.http.RestTemplateTransportClientFactory;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Credentials eureka / eureka (set below; production has no defaults): the registry and dashboard need them, health and info do not. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = { "EUREKA_USERNAME=eureka", "EUREKA_PASSWORD=eureka" })
class EurekaServerSecurityTest {

    @LocalServerPort
    private int port;
    @Autowired
    private TestRestTemplate rest;

    private ResponseEntity<String> get(TestRestTemplate template, String path) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        return template.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    @Test
    void registryApiRequiresCredentials() {
        ResponseEntity<String> anonymous = get(rest, "/eureka/apps");
        assertThat(anonymous.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(anonymous.getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("Basic realm=\"eureka\"");

        assertThat(get(rest.withBasicAuth("eureka", "wrong"), "/eureka/apps").getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<String> authenticated = get(rest.withBasicAuth("eureka", "eureka"), "/eureka/apps");
        assertThat(authenticated.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(authenticated.getBody()).contains("applications");
        assertThat(authenticated.getHeaders().containsKey(HttpHeaders.SET_COOKIE)).isFalse();
    }

    @Test
    void anonymousRegistrationIsRejected() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<String> response = rest.exchange("/eureka/apps/ROGUE-SERVICE", HttpMethod.POST,
                new HttpEntity<>("{\"instance\":{}}", headers), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(rest.exchange("/eureka/apps/ROGUE-SERVICE/x", HttpMethod.DELETE, null, String.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void dashboardRequiresCredentials() {
        assertThat(rest.getForEntity("/", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        ResponseEntity<String> dashboard = rest.withBasicAuth("eureka", "eureka").getForEntity("/", String.class);
        assertThat(dashboard.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dashboard.getBody()).containsIgnoringCase("eureka");
    }

    @Test
    void healthAndInfoArePublicButOtherActuatorPathsAreNot() {
        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("\"status\":\"UP\"");
        assertThat(rest.getForEntity("/actuator/info", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/actuator", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    /**
     * The transport the services' Eureka clients use (Spring Cloud Netflix 4.0 RestTemplate transport, Apache
     * HttpClient 5) sends the user-info of the service URL as HTTP Basic: register (POST), heartbeat (PUT), read
     * and cancel (DELETE) work with credentials in EUREKA_URL and are refused without them.
     */
    @Test
    void eurekaClientTransportAuthenticatesWithTheServiceUrlUserInfo() {
        RestTemplateTransportClientFactory factory = new RestTemplateTransportClientFactory();
        EurekaHttpClient client = factory.newClient(
                new DefaultEndpoint("http://eureka:eureka@localhost:" + port + "/eureka/"));
        EurekaHttpClient anonymous = factory.newClient(new DefaultEndpoint("http://localhost:" + port + "/eureka/"));
        InstanceInfo instance = instance("SECURITY-PROBE", "security-probe:1");
        try {
            assertThat(anonymous.register(instance).getStatusCode()).isEqualTo(401);

            assertThat(client.register(instance).getStatusCode()).isEqualTo(204);
            assertThat(client.sendHeartBeat("SECURITY-PROBE", "security-probe:1", instance, null).getStatusCode())
                    .isEqualTo(200);
            assertThat(client.getInstance("SECURITY-PROBE", "security-probe:1").getStatusCode()).isEqualTo(200);
            assertThat(anonymous.getInstance("SECURITY-PROBE", "security-probe:1").getStatusCode()).isEqualTo(401);
            assertThat(anonymous.cancel("SECURITY-PROBE", "security-probe:1").getStatusCode()).isEqualTo(401);
            assertThat(client.cancel("SECURITY-PROBE", "security-probe:1").getStatusCode()).isEqualTo(200);
            assertThat(get(rest.withBasicAuth("eureka", "eureka"), "/eureka/apps/SECURITY-PROBE/security-probe:1")
                    .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        } finally {
            client.shutdown();
            anonymous.shutdown();
        }
    }

    static InstanceInfo instance(String app, String id) {
        return InstanceInfo.Builder.newBuilder()
                .setAppName(app)
                .setInstanceId(id)
                .setHostName("localhost")
                .setIPAddr("127.0.0.1")
                .setPort(9999)
                .setVIPAddress(app.toLowerCase())
                .setDataCenterInfo(new MyDataCenterInfo(DataCenterInfo.Name.MyOwn))
                .setLeaseInfo(LeaseInfo.Builder.newBuilder().setRenewalIntervalInSecs(30).setDurationInSecs(90).build())
                .setStatus(InstanceInfo.InstanceStatus.UP)
                .build();
    }
}
