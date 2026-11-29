package com.example.springapp.controllers;

import com.example.common.security.AuthUser;
import com.example.springapp.dto.CreateUserRequest;
import com.example.springapp.dto.PasswordUpdateRequest;
import com.example.springapp.dto.RoleUpdateRequest;
import com.example.springapp.dto.StatusUpdateRequest;
import com.example.springapp.dto.UpdateUserRequest;
import com.example.springapp.service.UsersService;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Evaluates the real @PreAuthorize expressions of UsersController (C4 / SEC-2: administration is human-only). */
class UsersControllerAuthorizationTest {

    @Configuration
    @EnableMethodSecurity
    static class MethodSecurity {
        @Bean
        UsersService usersService() {
            return Mockito.mock(UsersService.class);
        }

        @Bean
        UsersController usersController(UsersService usersService) {
            return new UsersController(usersService);
        }
    }

    private static AnnotationConfigApplicationContext context;
    private static UsersController controller;
    private static UsersService usersService;

    private static final CreateUserRequest NEW_ADMIN =
            new CreateUserRequest("eve", "Eve", "eve@example.com", "Secret@123", "ADMIN", true);

    @BeforeAll
    static void start() {
        context = new AnnotationConfigApplicationContext(MethodSecurity.class);
        controller = context.getBean(UsersController.class);
        usersService = context.getBean(UsersService.class);
    }

    @AfterAll
    static void stop() {
        context.close();
    }

    @BeforeEach
    void resetMock() {
        clearInvocations(usersService);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    private static void signIn(String username, String... roles) {
        AuthUser user = new AuthUser(username, null, List.of(roles));
        List<SimpleGrantedAuthority> authorities = Arrays.stream(roles)
                .map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "token", authorities));
    }

    private static void denied(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AccessDeniedException.class);
    }

    private static void allowed(ThrowingCallable call) {
        assertThatCode(call).doesNotThrowAnyException();
    }

    @Test
    void serviceTokensCannotListCreateOrAdministerUsers() {
        signIn("order-service", "SERVICE");

        denied(() -> controller.list(null, null, 0, 20));
        denied(() -> controller.create(NEW_ADMIN));
        denied(() -> controller.changeRole("customer", new RoleUpdateRequest("ADMIN")));
        denied(() -> controller.changeStatus("customer", new StatusUpdateRequest(false)));
        denied(() -> controller.delete("customer"));
        verifyNoInteractions(usersService);
    }

    @Test
    void serviceTokensReachTheReadEndpointAndTheServiceLevelChecksOfTheOthers() {
        signIn("order-service", "SERVICE");

        allowed(() -> controller.get("customer"));
        verify(usersService).get(any(AuthUser.class), eq("customer"));
        // PUT /users/{id} and /password are open to any caller here; UsersService refuses SERVICE tokens
        allowed(() -> controller.update("customer", new UpdateUserRequest("X", null, null, null)));
        allowed(() -> controller.changePassword("customer", new PasswordUpdateRequest(null, "Secret@123")));
    }

    @Test
    void adminsCanAdministerUsers() {
        signIn("admin", "ADMIN");

        allowed(() -> controller.list(null, null, 0, 20));
        allowed(() -> controller.create(NEW_ADMIN));
        allowed(() -> controller.changeRole("customer", new RoleUpdateRequest("MANAGER")));
        allowed(() -> controller.changeStatus("customer", new StatusUpdateRequest(false)));
        allowed(() -> controller.delete("customer"));
    }

    @Test
    void managersCanListButNotAdminister() {
        signIn("manager", "MANAGER");

        allowed(() -> controller.list(null, null, 0, 20));
        denied(() -> controller.create(NEW_ADMIN));
        denied(() -> controller.changeRole("customer", new RoleUpdateRequest("ADMIN")));
        denied(() -> controller.changeStatus("customer", new StatusUpdateRequest(false)));
        denied(() -> controller.delete("customer"));
    }

    @Test
    void otherRolesCannotListUsers() {
        for (String role : List.of("CUSTOMER", "SUPPLIER", "WAREHOUSE_STAFF", "FINANCE")) {
            signIn("someone", role);
            denied(() -> controller.list(null, null, 0, 20));
        }
    }
}
