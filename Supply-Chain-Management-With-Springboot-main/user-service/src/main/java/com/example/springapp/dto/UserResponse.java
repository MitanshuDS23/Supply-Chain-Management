package com.example.springapp.dto;

import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.time.Instant;

/** Public user representation. Never contains the password. */
@JsonPropertyOrder({ "id", "fullName", "email", "role", "type", "isActive", "createdAt", "lastLoginAt", "supplierId" })
public record UserResponse(
        String id,
        String fullName,
        String email,
        Role role,
        String type,
        @JsonProperty("isActive") boolean isActive,
        Instant createdAt,
        Instant lastLoginAt,
        String supplierId) {

    public static UserResponse from(Users user) {
        Role role = user.effectiveRole();
        return new UserResponse(user.getId(), user.getFullName(), user.getEmail(), role, role.legacyType(),
                user.active(), user.getCreatedAt(), user.getLastLoginAt(), user.getSupplierId());
    }

    /** Copy with another lastLoginAt (login reports the new login time without touching the entity). */
    public UserResponse withLastLoginAt(Instant at) {
        return new UserResponse(id, fullName, email, role, type, isActive, createdAt, at, supplierId);
    }
}
