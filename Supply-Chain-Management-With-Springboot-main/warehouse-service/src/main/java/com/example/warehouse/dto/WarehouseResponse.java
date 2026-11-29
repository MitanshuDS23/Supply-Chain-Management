package com.example.warehouse.dto;

import com.example.warehouse.domain.Warehouse;

import java.time.Instant;

public record WarehouseResponse(Long id, String code, String name, String address, String city, String country,
        int capacity, String managerUsername, boolean active, Instant createdAt) {

    public static WarehouseResponse from(Warehouse w) {
        return new WarehouseResponse(w.getId(), w.getCode(), w.getName(), w.getAddress(), w.getCity(), w.getCountry(),
                w.getCapacity(), w.getManagerUsername(), w.isActive(), w.getCreatedAt());
    }
}
