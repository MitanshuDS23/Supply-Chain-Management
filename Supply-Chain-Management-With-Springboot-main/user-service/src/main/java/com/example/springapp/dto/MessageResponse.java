package com.example.springapp.dto;

/** A response that only carries a message, for example "User deleted successfully". */
public record MessageResponse(String message) {
}
