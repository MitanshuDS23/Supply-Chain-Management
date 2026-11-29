package com.example.notification.sender;

import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationChannel;
import com.example.notification.domain.NotificationSeverity;

/** Immutable snapshot of a notification handed to a {@link NotificationSender}. */
public record OutboundMessage(Long notificationId, String recipient, NotificationChannel channel,
        NotificationSeverity severity, String subject, String body) {

    public static OutboundMessage of(Notification n) {
        return new OutboundMessage(n.getId(), n.getRecipient(), n.getChannel(), n.getSeverity(), n.getTitle(),
                n.getMessage());
    }
}
