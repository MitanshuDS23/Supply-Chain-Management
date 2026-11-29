package com.example.common.events;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Sends events to Kafka. It never fails or slows down the business operation:
 * <ul>
 * <li>inside a database transaction the event is sent only after the commit, so a rolled-back change
 * never produces an event;</li>
 * <li>events are sent one by one on a single background thread, so they keep their order and a slow or
 * stopped Kafka never blocks a request;</li>
 * <li>if Kafka is down the problem is logged, not thrown.</li>
 * </ul>
 */
@Slf4j
@RequiredArgsConstructor
public class EventPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    /** One background thread, so events go out in the order they were published. */
    private final ExecutorService sender = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "scm-event-publisher");
        thread.setDaemon(true);
        return thread;
    });

    /** Stops accepting new events; already queued events are still sent. Called when the service shuts down. */
    public void shutdown() {
        sender.shutdown();
    }

    public void publish(String topic, Object key, Object event) {
        String recordKey = key == null ? null : String.valueOf(key);

        boolean insideTransaction = TransactionSynchronizationManager.isSynchronizationActive();
        if (!insideTransaction) {
            sendInBackground(topic, recordKey, event);
            return;
        }
        // Wait for the commit: if the transaction rolls back, the event is never sent.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sendInBackground(topic, recordKey, event);
            }
        });
    }

    private void sendInBackground(String topic, String key, Object event) {
        try {
            sender.execute(() -> send(topic, key, event));
        } catch (RejectedExecutionException e) {
            // The service is shutting down; never let event publishing fail the business operation.
            log.warn("Publisher stopped, dropped event on '{}' (key={})", topic, key);
        }
    }

    private void send(String topic, String key, Object event) {
        try {
            kafkaTemplate.send(topic, key, event).whenComplete((result, error) -> {
                if (error != null) {
                    log.warn("Kafka publish to '{}' failed (key={}): {}", topic, key, error.getMessage());
                } else {
                    log.debug("Published event to '{}' key={}", topic, key);
                }
            });
        } catch (Exception e) {
            log.warn("Kafka unavailable, skipped event on '{}' (key={}): {}", topic, key, e.getMessage());
        }
    }
}
