package com.example.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Edge gateway (port 8080). Routes {@code /api/**} to the services registered in Eureka, validates
 * JWTs, propagates a correlation id, applies CORS, rate-limits the auth endpoints and wraps every
 * route in a circuit breaker. Routes are defined in application.yml.
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
