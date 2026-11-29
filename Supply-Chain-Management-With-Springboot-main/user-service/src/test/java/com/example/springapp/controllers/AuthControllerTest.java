package com.example.springapp.controllers;

import com.example.springapp.dto.LoginRequest;
import com.example.springapp.service.AuthService;
import com.example.springapp.service.LoginLockedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthControllerTest {

    private final AuthService authService = Mockito.mock(AuthService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new AuthController(authService)).build();

    /** SEC-5: a locked account answers 429 with the common error body and Retry-After. */
    @Test
    void lockedAccountGets429WithRetryAfter() throws Exception {
        when(authService.login(any(LoginRequest.class))).thenThrow(new LoginLockedException(180));

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"bob\",\"password\":\"Secret@123\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "180"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").value("Too many failed login attempts; try again later"))
                .andExpect(jsonPath("$.path").value("/api/auth/login"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    /**
     * CC-6: the 429 is JSON whatever the client accepts. Without a fixed Content-Type, an Accept that no converter
     * can write a Map for made the handler itself fail, and the container answered 500 without Retry-After.
     */
    @ParameterizedTest
    @ValueSource(strings = { "application/xml", "text/html", "text/plain", "*/*" })
    void lockedAccountGetsTheJson429WhateverTheAcceptHeader(String accept) throws Exception {
        when(authService.login(any(LoginRequest.class))).thenThrow(new LoginLockedException(42));

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).accept(accept)
                        .content("{\"email\":\"bob\",\"password\":\"Secret@123\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.message").value("Too many failed login attempts; try again later"));
    }
}
