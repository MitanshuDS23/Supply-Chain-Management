package com.example.common.events;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;

import java.util.Map;

/**
 * Keeps Kafka records that still fail after all retries: each one is copied, with its key and value, to a
 * "dead-letter topic" (the name of the original topic plus ".DLT"). Nothing reads these topics; to replay a
 * record, send its value to the original topic again once the cause is fixed.
 */
@Slf4j
public final class KafkaDeadLetters implements DisposableBean {

    public static final String SUFFIX = ".DLT";

    private final DefaultKafkaProducerFactory<String, String> producerFactory;
    private final ConsumerRecordRecoverer recoverer;

    /** @param connectionProps broker address and reconnect settings shared by the service's Kafka clients */
    KafkaDeadLetters(Map<String, Object> connectionProps) {
        // Own producer: consumed records are plain strings, the platform's KafkaTemplate turns objects into JSON.
        Map<String, Object> props = KafkaCommonAutoConfiguration.producerProps(connectionProps);
        this.producerFactory = new DefaultKafkaProducerFactory<>(props, new StringSerializer(), new StringSerializer());
        this.recoverer = recoverer(new KafkaTemplate<>(producerFactory));
    }

    /** Returns the handler that Kafka's error handler calls for a record that failed all its retries. */
    public ConsumerRecordRecoverer recoverer() {
        return recoverer;
    }

    /** Builds that handler: it logs the failed record at ERROR, then copies it to its dead-letter topic. */
    static ConsumerRecordRecoverer recoverer(KafkaOperations<String, String> template) {
        // partition -1: let Kafka choose, so the dead-letter topic needs only one partition
        DeadLetterPublishingRecoverer deadLetterPublisher = new DeadLetterPublishingRecoverer(template,
                (record, error) -> new TopicPartition(record.topic() + SUFFIX, -1));
        return (record, error) -> logAndPark(deadLetterPublisher, record, error);
    }

    private static void logAndPark(DeadLetterPublishingRecoverer deadLetterPublisher, ConsumerRecord<?, ?> record,
            Exception error) {
        Throwable cause = NestedExceptionUtils.getMostSpecificCause(error);
        log.error("Skipping Kafka record topic={} partition={} offset={} key={} after retries: {}: {} "
                + "(parked on {}{} for replay)", record.topic(), record.partition(), record.offset(),
                record.key(), cause.getClass().getSimpleName(), cause.getMessage(), record.topic(), SUFFIX);
        try {
            deadLetterPublisher.accept(record, error);
        } catch (RuntimeException e) {
            // the copy itself failed: log that too and let the consumer move on
            log.error("Could not park Kafka record topic={} partition={} offset={} on {}{}: {}", record.topic(),
                    record.partition(), record.offset(), record.topic(), SUFFIX,
                    NestedExceptionUtils.getMostSpecificCause(e).getMessage());
        }
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
