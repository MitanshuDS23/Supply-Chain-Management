package com.example.notification.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * A notification addressed to a username or to every holder of a role ("ROLE:&lt;ROLE&gt;").
 * Inbox read state is tracked per reader in NotificationRead; the row's own read flag only reflects the
 * directly addressed user (shown in the admin listing).
 * Text coming from events is cut to the column sizes so an unusual payload can never fail the insert.
 */
@Entity
@Table(name = "notifications", indexes = {
        @Index(name = "idx_notification_recipient", columnList = "recipient"),
        @Index(name = "idx_notification_read", columnList = "is_read"),
        @Index(name = "idx_notification_inbox", columnList = "recipient,delivery_copy,is_read")
})
@Getter
@Setter
@NoArgsConstructor
public class Notification {

    public static final int MAX_RECIPIENT = 150;
    public static final int MAX_TITLE = 200;
    public static final int MAX_MESSAGE = 2000;
    public static final int MAX_REFERENCE_TYPE = 50;
    public static final int MAX_REFERENCE_ID = 100;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 150)
    private String recipient;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private NotificationChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private NotificationType type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private NotificationSeverity severity;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(nullable = false, length = 2000)
    private String message;

    @Column(name = "reference_type", length = 50)
    private String referenceType;

    @Column(name = "reference_id", length = 100)
    private String referenceId;

    /** "read" is a reserved word in MySQL, hence the column name. */
    @Column(name = "is_read", nullable = false)
    private boolean read;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "read_at")
    private LocalDateTime readAt;

    /**
     * True for the EMAIL copy automatically made of a CRITICAL notification: it records the external
     * delivery and is kept out of the inbox so the alert is not listed twice. Not part of the JSON.
     */
    @Column(name = "delivery_copy", nullable = false)
    private boolean deliveryCopy;

    public static Notification create(String recipient, NotificationChannel channel, NotificationType type,
            NotificationSeverity severity, String title, String message, String referenceType, String referenceId,
            LocalDateTime now) {
        Notification n = new Notification();
        n.recipient = recipient;
        n.channel = channel;
        n.type = type;
        n.severity = severity;
        n.title = truncate(title, MAX_TITLE);
        n.message = truncate(message, MAX_MESSAGE);
        n.referenceType = truncate(referenceType, MAX_REFERENCE_TYPE);
        n.referenceId = truncate(referenceId, MAX_REFERENCE_ID);
        n.read = false;
        n.createdAt = now;
        return n;
    }

    /** The EMAIL copy of a CRITICAL alert: same content, delivered externally, hidden from the inbox. */
    public Notification emailDeliveryCopy() {
        Notification copy = create(recipient, NotificationChannel.EMAIL, type, severity, title, message, referenceType,
                referenceId, createdAt);
        copy.deliveryCopy = true;
        return copy;
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max - 1) + "\u2026";
    }

    /** Idempotent: the first read time is kept. */
    public void markRead(LocalDateTime now) {
        if (!read) {
            read = true;
            readAt = now;
        }
    }
}
