package com.example.notification.dto;

import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationChannel;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;

import java.time.LocalDateTime;

/** Notification JSON as defined in docs/ARCHITECTURE.md. */
public record NotificationResponse(Long id, String recipient, NotificationChannel channel, NotificationType type,
        NotificationSeverity severity, String title, String message, String referenceType, String referenceId,
        boolean read, LocalDateTime createdAt, LocalDateTime readAt) {

    /** As seen by one reader: read/readAt come from that reader's receipt (null = unread). */
    public static NotificationResponse forReader(Notification n, LocalDateTime readAt) {
        return new NotificationResponse(n.getId(), n.getRecipient(), n.getChannel(), n.getType(), n.getSeverity(),
                n.getTitle(), n.getMessage(), n.getReferenceType(), n.getReferenceId(), readAt != null,
                n.getCreatedAt(), readAt);
    }

    /** Row-level view used by the admin listing (read = read by the addressed user, for direct notifications). */
    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.getId(), n.getRecipient(), n.getChannel(), n.getType(), n.getSeverity(),
                n.getTitle(), n.getMessage(), n.getReferenceType(), n.getReferenceId(), n.isRead(), n.getCreatedAt(),
                n.getReadAt());
    }
}
