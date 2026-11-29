package com.example.common.events;

import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;

import java.util.HashMap;
import java.util.Map;

/**
 * Keeps Kafka records that still fail after all retries, so no business event is lost: the record is copied
 * to the topic {@code <topic>.DLT} ("dead-letter topic") with its original key and value. Spring Kafka adds
 * headers with the original topic, partition, offset and the error. Nothing reads the dead-letter topics; to
 * replay a record, send its value to the original topic again once the cause is fixed.
 *
 * <p>It has its own producer because consumed records are plain strings, while the platform's KafkaTemplate
 * turns objects into JSON. If the copy itself fails, that is logged and the consumer moves on.
 */
@Slf4j
public final class KafkaDeadLetters implements DisposableBean {

    public static final String SUFFIX = ".DLT";

    private final DefaultKafkaProducerFactory<String, String> producerFactory;
    private final ConsumerRecordRecoverer recoverer;

    /** @param connectionProps broker address and reconnect settings shared by the service's Kafka clients */
    KafkaDeadLetters(Map<String, Object> connectionProps) {
        Map<String, Object> props = new HashMap<>(connectionProps);
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3000);
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
        props.put(ProducerConfig.ACKS_CONFIG, "all");
        this.producerFactory = new DefaultKafkaProducerFactory<>(props, new StringSerializer(), new StringSerializer());
        this.recoverer = recoverer(new KafkaTemplate<>(producerFactory));
    }

    /** Called by the Kafka error handler when a record has failed all its retries. */
    public ConsumerRecordRecoverer recoverer() {
        return recoverer;
    }

    /** Logs the failed record at ERROR, then copies it to its dead-letter topic. */
    static ConsumerRecordRecoverer recoverer(KafkaOperations<String, String> template) {
        // partition -1: let Kafka choose, so the dead-letter topic needs only one partition
        DeadLetterPublishingRecoverer deadLetterPublisher = new DeadLetterPublishingRecoverer(template,
                (record, error) -> new TopicPartition(record.topic() + SUFFIX, -1));

        return (record, error) -> {
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(error);
            log.error("Skipping Kafka record topic={} partition={} offset={} key={} after retries: {}: {} "
                    + "(parked on {}{} for replay)", record.topic(), record.partition(), record.offset(),
                    record.key(), cause.getClass().getSimpleName(), cause.getMessage(), record.topic(), SUFFIX);
            try {
                deadLetterPublisher.accept(record, error);
            } catch (RuntimeException e) {
                log.error("Could not park Kafka record topic={} partition={} offset={} on {}{}: {}", record.topic(),
                        record.partition(), record.offset(), record.topic(), SUFFIX,
                        NestedExceptionUtils.getMostSpecificCause(e).getMessage());
            }
        };
    }

    @Override
    public void destroy() {
        producerFactory.destroy();
    }
}
