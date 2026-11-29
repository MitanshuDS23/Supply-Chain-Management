package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Account created by an administrator (any role except SERVICE; default CUSTOMER). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class CreateUserRequest {

    @NotBlank(message = "Username (id) is required")
    @Size(min = 3, max = 50, message = "Username must be between 3 and 50 characters")
    @Pattern(regexp = ValidationPatterns.USERNAME, message = ValidationPatterns.USERNAME_MESSAGE)
    @JsonAlias("username")
    private String id;

    @NotBlank(message = "Full name is required")
    @Size(max = 100, message = "Full name must be at most 100 characters")
    private String fullName;

    @NotBlank(message = "Email is required")
    @Email(message = "Email must be a valid email address")
    @Size(max = 255, message = "Email must be at most 255 characters")
    private String email;

    @NotBlank(message = "Password is required")
    @Size(min = ValidationPatterns.PASSWORD_MIN, max = ValidationPatterns.PASSWORD_MAX,
            message = ValidationPatterns.PASSWORD_MESSAGE)
    private String password;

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

    public CreateUserRequest(String id, String fullName, String email, String password, String role,
            Boolean isActive) {
        this(id, fullName, email, password, role, isActive, null);
    }
}
