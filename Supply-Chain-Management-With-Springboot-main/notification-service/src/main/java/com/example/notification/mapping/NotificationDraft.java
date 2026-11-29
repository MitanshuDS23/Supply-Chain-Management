package com.example.notification.mapping;

import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;

/** What an event should tell one recipient (username or "ROLE:&lt;ROLE&gt;"). */
public record NotificationDraft(String recipient, NotificationType type, NotificationSeverity severity, String title,
        String message, String referenceType, String referenceId) {
}
