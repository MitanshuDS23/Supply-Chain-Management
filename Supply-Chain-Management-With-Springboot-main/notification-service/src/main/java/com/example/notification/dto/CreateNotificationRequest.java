package com.example.notification.dto;

import com.example.notification.domain.NotificationChannel;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Manual notification (MANAGEMENT). channel defaults to IN_APP, type to SYSTEM, severity to INFO. */
public record CreateNotificationRequest(
        @NotBlank(message = "recipient is required") @Size(max = 150) String recipient,
        NotificationChannel channel,
        NotificationType type,
        NotificationSeverity severity,
        @NotBlank(message = "title is required") @Size(max = 200) String title,
        @NotBlank(message = "message is required") @Size(max = 2000) String message,
        @Size(max = 50) String referenceType,
        @Size(max = 100) String referenceId) {
}
