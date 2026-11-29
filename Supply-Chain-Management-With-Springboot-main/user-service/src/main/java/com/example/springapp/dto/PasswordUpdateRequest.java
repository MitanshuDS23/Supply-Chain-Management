package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * {@code oldpassword} is required when users change their own password; an ADMIN resetting someone
 * else's password may omit it.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class PasswordUpdateRequest {

    @JsonAlias({ "oldPassword", "currentPassword" })
    @Size(max = 255)
    private String oldpassword;

    @NotBlank(message = "New password is required")
    @Size(min = ValidationPatterns.PASSWORD_MIN, max = ValidationPatterns.PASSWORD_MAX,
            message = ValidationPatterns.PASSWORD_MESSAGE)
    @JsonAlias("newPassword")
    private String newpassword;
}
