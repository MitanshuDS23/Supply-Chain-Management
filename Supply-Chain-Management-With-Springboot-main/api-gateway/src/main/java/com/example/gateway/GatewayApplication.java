package com.example.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Edge gateway (port 8080): routes /api/** to the services in Eureka, checks JWTs, gives each request an id,
 * applies CORS, rate-limits login and signup and puts every route behind a circuit breaker (see application.yml).
 */
@SpringBootApplication
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
