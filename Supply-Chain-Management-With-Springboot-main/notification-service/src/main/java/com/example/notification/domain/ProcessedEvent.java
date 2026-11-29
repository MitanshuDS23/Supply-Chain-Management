package com.example.notification.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

import java.time.LocalDateTime;

/** Fingerprint of a consumed Kafka event; its primary key makes event handling idempotent. */
@Entity
@Table(name = "processed_events")
@Getter
@NoArgsConstructor
public class ProcessedEvent implements Persistable<String> {

    @Id
    @Column(name = "event_key", length = 64)
    private String eventKey;

    @Column(length = 100)
    private String topic;

    @Column(name = "processed_at", nullable = false)
    private LocalDateTime processedAt;

    @Transient
    private boolean fresh;

    public ProcessedEvent(String eventKey, String topic, LocalDateTime processedAt) {
        this.eventKey = eventKey;
        this.topic = topic;
        this.processedAt = processedAt;
        this.fresh = true;
    }

    @Override
    public String getId() {
        return eventKey;
    }

    /** Always INSERT (never merge), so a duplicate key fails instead of silently updating. */
    @Override
    public boolean isNew() {
        return fresh;
    }
}
