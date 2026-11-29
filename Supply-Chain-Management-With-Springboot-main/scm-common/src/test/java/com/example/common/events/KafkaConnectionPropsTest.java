package com.example.common.events;

import org.apache.kafka.clients.CommonClientConfigs;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KafkaConnectionPropsTest {

    @Test
    void usesTheConfiguredBrokerAndAReadableReconnectBackoff() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.kafka.bootstrap-servers", "kafka:9092");

        Map<String, Object> props = KafkaCommonAutoConfiguration.connectionProps(env);

        assertThat(props).containsEntry(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, "kafka:9092")
                .containsEntry(CommonClientConfigs.RECONNECT_BACKOFF_MS_CONFIG, 1000L)
                .containsEntry(CommonClientConfigs.RECONNECT_BACKOFF_MAX_MS_CONFIG, 30000L);
    }

    @Test
    void reconnectBackoffIsConfigurable() {
        MockEnvironment env = new MockEnvironment().withProperty("spring.kafka.bootstrap-servers", "kafka:9092")
                .withProperty("scm.kafka.reconnect-backoff-ms", "250")
                .withProperty("scm.kafka.reconnect-backoff-max-ms", "5000");

        assertThat(KafkaCommonAutoConfiguration.connectionProps(env))
                .containsEntry(CommonClientConfigs.RECONNECT_BACKOFF_MS_CONFIG, 250L)
                .containsEntry(CommonClientConfigs.RECONNECT_BACKOFF_MAX_MS_CONFIG, 5000L);
    }

    @Test
    void aMissingBrokerAddressFailsWithAClearMessage() {
        assertThatThrownBy(() -> KafkaCommonAutoConfiguration.connectionProps(new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("KAFKA_BOOTSTRAP_SERVERS");
    }
}
