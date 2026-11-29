package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Partial profile update; null fields are left untouched. {@code role} and {@code isActive} may only
 * be changed by an ADMIN.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class UpdateUserRequest {

    @Size(max = 100, message = "Full name must be at most 100 characters")
    private String fullName;

    @Email(message = "Email must be a valid email address")
    @Size(max = 255, message = "Email must be at most 255 characters")
    private String email;

    private String role;

    @JsonAlias("active")
    private Boolean isActive;

    /**
     * SUPPLIER accounts only (ADMIN): links the login to a supplier record, e.g. SUP-1001. "" clears it. Otherwise
     * 1..50 of [A-Za-z0-9._-], not "." or "..", as product-service accepts supplier ids.
     */
    @Size(max = 50, message = ValidationPatterns.SUPPLIER_ID_SIZE_MESSAGE)
    @Pattern(regexp = ValidationPatterns.SUPPLIER_ID, message = ValidationPatterns.SUPPLIER_ID_MESSAGE)
    private String supplierId;

    public UpdateUserRequest(String fullName, String email, String role, Boolean isActive) {
        this(fullName, email, role, isActive, null);
    }
}
