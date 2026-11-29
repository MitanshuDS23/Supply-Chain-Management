package com.example.common.events;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.util.backoff.BackOffExecution;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class KafkaRetryBackOffTest {

    private static List<Long> intervals(MockEnvironment env) {
        BackOffExecution exec = KafkaCommonAutoConfiguration.retryBackOff(env).start();
        List<Long> out = new ArrayList<>();
        for (long next = exec.nextBackOff(); next != BackOffExecution.STOP; next = exec.nextBackOff()) {
            out.add(next);
            if (out.size() > 50) {
                break;
            }
        }
        return out;
    }

    @Test
    void defaultRetriesSurviveAShortOutageOfTheOwningService() {
        assertThat(intervals(new MockEnvironment()))
                .containsExactly(1000L, 2000L, 4000L, 8000L, 16000L, 30000L);
    }

    @Test
    void retriesAreConfigurable() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("scm.kafka.retry.attempts", "3")
                .withProperty("scm.kafka.retry.initial-interval-ms", "100")
                .withProperty("scm.kafka.retry.max-interval-ms", "250");
        assertThat(intervals(env)).containsExactly(100L, 200L, 250L);
        assertThat(intervals(new MockEnvironment().withProperty("scm.kafka.retry.attempts", "0"))).isEmpty();
    }
}
