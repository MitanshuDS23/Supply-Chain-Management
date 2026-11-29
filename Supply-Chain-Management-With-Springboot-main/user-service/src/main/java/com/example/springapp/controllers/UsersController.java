package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.CreateUserRequest;
import com.example.springapp.dto.MessageResponse;
import com.example.springapp.dto.PasswordUpdateRequest;
import com.example.springapp.dto.RoleUpdateRequest;
import com.example.springapp.dto.StatusUpdateRequest;
import com.example.springapp.dto.UpdateUserRequest;
import com.example.springapp.dto.UserResponse;
import com.example.springapp.service.UsersService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for user administration (reached through the gateway as /api/users). The rules about your own
 * account versus other accounts are in {@link UsersService}. Administration is for people only: a SERVICE token
 * may read an account (GET /users/{id}) but never list, create or change one.
 */
@RestController
@RequestMapping("/users")
@RequiredArgsConstructor
public class UsersController {

    /** ADMIN or MANAGER; unlike Authz.MANAGEMENT, SERVICE tokens are refused. */
    static final String LIST_USERS = "hasAnyRole('ADMIN','MANAGER')";

    private final UsersService usersService;

    @GetMapping
    @PreAuthorize(LIST_USERS)
    public Page<UserResponse> list(@RequestParam(required = false) String role,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return usersService.list(role, search, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(Authz.ADMIN_ONLY)
    public UserResponse create(@Valid @RequestBody CreateUserRequest request) {
        return usersService.create(request);
    }

    /** Self, MANAGER/ADMIN, or a SERVICE token (any account: role and isActive are in the response). */
    @GetMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public UserResponse get(@PathVariable String id) {
        return usersService.get(CurrentUser.require(), id);
    }

    /** Self: fullName/email. ADMIN: also role/isActive/supplierId. SERVICE tokens: 403. */
    @PutMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public UserResponse update(@PathVariable String id, @Valid @RequestBody UpdateUserRequest request) {
        return usersService.update(CurrentUser.require(), id, request);
    }

    @PutMapping("/{id}/role")
    @PreAuthorize(Authz.ADMIN_ONLY)
    public UserResponse changeRole(@PathVariable String id, @Valid @RequestBody RoleUpdateRequest request) {
        return usersService.changeRole(CurrentUser.require(), id, request.getRole());
    }

    @PutMapping("/{id}/status")
    @PreAuthorize(Authz.ADMIN_ONLY)
    public UserResponse changeStatus(@PathVariable String id, @Valid @RequestBody StatusUpdateRequest request) {
        return usersService.changeStatus(CurrentUser.require(), id, request.getActive());
    }

    /** Self with the current password, or ADMIN reset. SERVICE tokens: 403. */
    @PutMapping("/{id}/password")
    @PreAuthorize(Authz.AUTHENTICATED)
    public MessageResponse changePassword(@PathVariable String id,
            @Valid @RequestBody PasswordUpdateRequest request) {
        usersService.changePassword(CurrentUser.require(), id, request);
        return new MessageResponse("Password updated successfully");
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.ADMIN_ONLY)
    public MessageResponse delete(@PathVariable String id) {
        usersService.delete(CurrentUser.require(), id);
        return new MessageResponse("User deleted successfully");
    }
}
