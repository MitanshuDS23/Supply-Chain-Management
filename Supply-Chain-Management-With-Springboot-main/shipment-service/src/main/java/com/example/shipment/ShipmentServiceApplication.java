package com.example.shipment;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;

import java.time.Clock;

/** Starts the shipment-service: shipments for orders, their delivery agents, status and tracking history. */
@SpringBootApplication
@EnableFeignClients
public class ShipmentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(ShipmentServiceApplication.class, args);
    }

    /** The clock that the current time is read from. Tests use a fixed clock instead. */
    @Bean
    public Clock clock() {
        return Clock.systemDefaultZone();
    }
}
