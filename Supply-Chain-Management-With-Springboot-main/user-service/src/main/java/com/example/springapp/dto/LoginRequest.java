package com.example.springapp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Login with {@code email} or {@code username}; the {@code email} field may also hold a username
 * (the frontend's single "email or username" input).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class LoginRequest {

    @Size(max = 255)
    private String email;

    @Size(max = 255)
    private String username;

    @NotBlank(message = "Password is required")
    @Size(max = 255)
    private String password;

    /** The identifier to look the account up by: {@code email} if given, else {@code username}. */
    public String identifier() {
        if (email != null && !email.isBlank()) {
            return email.trim();
        }
        if (username != null && !username.isBlank()) {
            return username.trim();
        }
        return null;
    }
}
