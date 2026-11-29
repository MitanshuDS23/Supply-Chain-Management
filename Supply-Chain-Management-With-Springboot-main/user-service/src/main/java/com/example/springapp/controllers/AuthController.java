package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.common.web.ErrorBody;
import com.example.springapp.dto.AuthResponse;
import com.example.springapp.dto.LoginRequest;
import com.example.springapp.dto.MessageResponse;
import com.example.springapp.dto.SignupRequest;
import com.example.springapp.dto.UserResponse;
import com.example.springapp.service.AuthService;
import com.example.springapp.service.LoginLockedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** REST endpoints for signup, login, logout and the logged-in user (/api/auth). */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /** Public (security.public-paths). */
    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("permitAll()")
    public AuthResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }

    /** Public (security.public-paths). 429 + Retry-After while the account is locked. */
    @PostMapping("/login")
    @PreAuthorize("permitAll()")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @GetMapping("/me")
    @PreAuthorize(Authz.AUTHENTICATED)
    public UserResponse me() {
        return authService.me(CurrentUser.require());
    }

    /** Nothing is stored on the server for a login, so there is nothing to remove: the client drops its token. */
    @PostMapping("/logout")
    @PreAuthorize(Authz.AUTHENTICATED)
    public MessageResponse logout() {
        return new MessageResponse("Logout successful");
    }

    /**
     * The 429 for a locked account: the usual error body plus the Retry-After header (seconds until the lock
     * ends). The Content-Type is set by hand so that the answer is JSON whatever the client's Accept header
     * says; otherwise an Accept like application/xml would turn the 429 into a 500.
     */
    @ExceptionHandler(LoginLockedException.class)
    public ResponseEntity<Map<String, Object>> loginLocked(LoginLockedException e, HttpServletRequest request) {
        HttpStatus status = e.getStatus();
        Map<String, Object> body = ErrorBody.of(status.value(), status.getReasonPhrase(), e.getMessage(),
                request.getRequestURI());
        return ResponseEntity.status(status)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(e.getRetryAfterSeconds()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body);
    }
}
