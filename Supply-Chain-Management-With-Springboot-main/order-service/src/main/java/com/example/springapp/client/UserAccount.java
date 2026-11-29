package com.example.springapp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Locale;

/**
 * The fields of user-service's User JSON that order-service checks: {@code {id, role, type, isActive, ...}}.
 * {@code role} is the role name (e.g. "CUSTOMER") and {@code type} is its old lower-case copy. The active
 * flag is sent as {@code isActive}; {@code active} is accepted too in case it is renamed.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UserAccount(
        @JsonProperty("id") String id,
        @JsonProperty("role") String role,
        @JsonProperty("type") String type,
        @JsonProperty("isActive") Boolean isActive,
        @JsonProperty("active") Boolean active) {

    private static final String CUSTOMER = "CUSTOMER";

    /** True for a CUSTOMER account. The old {@code type} is used only when {@code role} is missing. */
    public boolean hasCustomerRole() {
        boolean roleGiven = role != null && !role.isBlank();
        String roleName = roleGiven ? role : type;
        return roleName != null && CUSTOMER.equals(roleName.trim().toUpperCase(Locale.ROOT));
    }

    /** True only when the account says it is active. A response without the flag counts as inactive. */
    public boolean enabled() {
        Boolean flag = isActive != null ? isActive : active;
        return Boolean.TRUE.equals(flag);
    }
}
