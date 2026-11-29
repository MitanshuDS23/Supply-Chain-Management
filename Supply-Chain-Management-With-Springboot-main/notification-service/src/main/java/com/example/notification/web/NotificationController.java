package com.example.notification.web;

import com.example.common.security.Authz;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import com.example.notification.dto.CreateNotificationRequest;
import com.example.notification.dto.NotificationResponse;
import com.example.notification.service.NotificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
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

import java.util.Map;

/** REST endpoints for notifications (reached through the gateway as /api/notifications). */
@RestController
@RequestMapping("/notifications")
@Validated
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;

    // ---------------------------------------------------------------- personal inbox

    @GetMapping("/me")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Page<NotificationResponse> mine(@RequestParam(defaultValue = "false") boolean unreadOnly,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return notificationService.listMine(unreadOnly, page, size);
    }

    @GetMapping("/me/unread-count")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Map<String, Long> unreadCount() {
        return Map.of("count", notificationService.unreadCount());
    }

    @PutMapping("/{id}/read")
    @PreAuthorize(Authz.AUTHENTICATED)
    public NotificationResponse markRead(@PathVariable Long id) {
        return notificationService.markRead(id);
    }

    @PutMapping("/me/read-all")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Map<String, Object> markAllRead() {
        int updated = notificationService.markAllRead();
        return Map.of("message", updated + " notification(s) marked as read", "count", updated);
    }

    // ---------------------------------------------------------------- administration

    @GetMapping
    @PreAuthorize(Authz.MANAGEMENT)
    public Page<NotificationResponse> list(@RequestParam(required = false) NotificationType type,
            @RequestParam(required = false) NotificationSeverity severity,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return notificationService.listAll(type, severity, page, size);
    }

    @PostMapping
    @PreAuthorize(Authz.MANAGEMENT)
    @ResponseStatus(HttpStatus.CREATED)
    public NotificationResponse create(@Valid @RequestBody CreateNotificationRequest request) {
        return notificationService.create(request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.MANAGEMENT)
    public Map<String, String> delete(@PathVariable Long id) {
        notificationService.delete(id);
        return Map.of("message", "Notification " + id + " deleted");
    }
}
