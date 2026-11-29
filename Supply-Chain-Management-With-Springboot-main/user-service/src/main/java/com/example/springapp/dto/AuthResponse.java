package com.example.springapp.dto;

/** Returned by signup and login. {@code expiresIn} is the token lifetime in seconds. */
public record AuthResponse(String message, String token, String tokenType, long expiresIn, UserResponse user) {

    public static final String BEARER = "Bearer";
}
