package com.example.notification.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Per-user read receipt. Read state is tracked per reader, so a notification addressed to a role
 * ("ROLE:MANAGER") or a party stays unread for every other member until each of them reads it.
 */
@Entity
@Table(name = "notification_reads",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_read", columnNames = { "notification_id", "username" }),
        indexes = @Index(name = "idx_notification_read_user", columnList = "username,notification_id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotificationRead {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "notification_id", nullable = false)
    private Long notificationId;

    @Column(name = "username", nullable = false, length = 100)
    private String username;

    @Column(name = "read_at", nullable = false)
    private LocalDateTime readAt;

    public NotificationRead(Long notificationId, String username, LocalDateTime readAt) {
        this.notificationId = notificationId;
        this.username = username;
        this.readAt = readAt;
    }
}
