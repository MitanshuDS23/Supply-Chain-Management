package com.example.common.events;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.KafkaException;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.support.SendResult;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KafkaDeadLettersTest {

    @SuppressWarnings({ "unchecked", "rawtypes" })
    @Test
    void aRecordThatKeepsFailingIsParkedOnItsDeadLetterTopic() {
        KafkaOperations<String, String> template = mock(KafkaOperations.class);
        when(template.send(any(ProducerRecord.class))).thenAnswer(inv -> {
            ProducerRecord<String, String> out = inv.getArgument(0);
            return CompletableFuture.completedFuture(new SendResult<>(out,
                    new RecordMetadata(new TopicPartition(out.topic(), 0), 0, 0, 0, 0, 0)));
        });
        ConsumerRecordRecoverer recoverer = KafkaDeadLetters.recoverer(template);

        recoverer.accept(new ConsumerRecord<>("order-events", 2, 41L, "7", "{\"orderId\":7}"),
                new RuntimeException("order-service is unavailable"));

        ArgumentCaptor<ProducerRecord> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo("order-events.DLT");
        assertThat(sent.getValue().partition()).isNull();
        assertThat(sent.getValue().key()).isEqualTo("7");
        assertThat(sent.getValue().value()).isEqualTo("{\"orderId\":7}");
        assertThat(sent.getValue().headers().lastHeader("kafka_dlt-original-topic")).isNotNull();
    }

    @SuppressWarnings("unchecked")
    @Test
    void aFailureToParkTheRecordIsLoggedAndTheConsumerMovesOn() {
        KafkaOperations<String, String> template = mock(KafkaOperations.class);
        when(template.send(any(ProducerRecord.class))).thenThrow(new KafkaException("broker down"));
        ConsumerRecordRecoverer recoverer = KafkaDeadLetters.recoverer(template);

        assertThatCode(() -> recoverer.accept(new ConsumerRecord<>("order-events", 0, 1L, "1", "{}"),
                new RuntimeException("boom"))).doesNotThrowAnyException();
    }
}
