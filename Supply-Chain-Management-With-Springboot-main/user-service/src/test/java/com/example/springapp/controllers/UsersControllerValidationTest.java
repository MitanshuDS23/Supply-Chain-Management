package com.example.springapp.controllers;

import com.example.common.security.AuthUser;
import com.example.common.web.GlobalExceptionHandler;
import com.example.springapp.dto.CreateUserRequest;
import com.example.springapp.dto.UpdateUserRequest;
import com.example.springapp.service.UsersService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * supplierId on POST /users and PUT /users/{id} follows product-service's supplier id grammar: "" clears the link,
 * anything else is 1..50 of [A-Za-z0-9._-] and not "." or ".."; a violation is a 400 with fieldErrors.supplierId.
 */
class UsersControllerValidationTest {

    private final UsersService usersService = Mockito.mock(UsersService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new UsersController(usersService))
            .setControllerAdvice(new GlobalExceptionHandler()).build();
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void signInAsAdmin() {
        AuthUser admin = new AuthUser("admin", "admin@scm.local", List.of("ADMIN"));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(admin, "token",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private String createBody(String supplierId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "acme");
        body.put("fullName", "Acme Ltd");
        body.put("email", "acme@scm.local");
        body.put("password", "Secret@123");
        body.put("role", "SUPPLIER");
        body.put("supplierId", supplierId);
        return json.writeValueAsString(body);
    }

    private String updateBody(String supplierId) throws Exception {
        return json.writeValueAsString(Map.of("supplierId", supplierId));
    }

    @ParameterizedTest
    @ValueSource(strings = { ".", "..", "SUP 1001", "SUP/1001", "sup%2F1001", "a;b",
            "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx" /* 51 */ })
    void anUnaddressableSupplierIdIs400WithAFieldError(String supplierId) throws Exception {
        mvc.perform(post("/users").contentType(MediaType.APPLICATION_JSON).content(createBody(supplierId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.fieldErrors.supplierId").isString());
        mvc.perform(put("/users/acme").contentType(MediaType.APPLICATION_JSON).content(updateBody(supplierId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.supplierId").isString());
        verifyNoInteractions(usersService);
    }

    @ParameterizedTest
    @ValueSource(strings = { "", "SUP-1001", "acme.co", "..." })
    void anAddressableSupplierIdOrTheEmptyStringIsAccepted(String supplierId) throws Exception {
        mvc.perform(post("/users").contentType(MediaType.APPLICATION_JSON).content(createBody(supplierId)))
                .andExpect(status().isCreated());
        mvc.perform(put("/users/acme").contentType(MediaType.APPLICATION_JSON).content(updateBody(supplierId)))
                .andExpect(status().isOk());
        verify(usersService).create(any(CreateUserRequest.class));
        verify(usersService).update(any(AuthUser.class), eq("acme"), any(UpdateUserRequest.class));
    }
}
