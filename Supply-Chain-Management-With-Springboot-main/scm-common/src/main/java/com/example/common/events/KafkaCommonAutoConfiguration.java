package com.example.common.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.kafka.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.converter.StringJsonMessageConverter;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

import java.util.HashMap;
import java.util.Map;

/**
 * Kafka setup of every service that uses Kafka; it runs before Spring Boot's own, so its beans replace Boot's.
 * Events are sent as JSON. Listeners read the JSON as text and Spring turns it into the parameter type of each
 * listener method, so every listener can use its own event class. A record that keeps failing is retried, then
 * logged and copied to its dead-letter topic (see KafkaDeadLetters).
 */
@AutoConfiguration(before = KafkaAutoConfiguration.class, after = JacksonAutoConfiguration.class)
@ConditionalOnClass(KafkaTemplate.class)
public class KafkaCommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public ProducerFactory<String, Object> producerFactory(Environment env, ObjectMapper objectMapper) {
        Map<String, Object> props = producerProps(connectionProps(env));
        JsonSerializer<Object> valueSerializer = new JsonSerializer<>(objectMapper);
        // no header with the Java class name: every service has its own event classes
        valueSerializer.setAddTypeInfo(false);
        return new DefaultKafkaProducerFactory<>(props, new StringSerializer(), valueSerializer);
    }

    @Bean
    @ConditionalOnMissingBean
    public KafkaTemplate<String, Object> kafkaTemplate(ProducerFactory<String, Object> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean
    public EventPublisher eventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        return new EventPublisher(kafkaTemplate);
    }

    @Bean
    @ConditionalOnMissingBean
    public ConsumerFactory<String, String> consumerFactory(Environment env) {
        Map<String, Object> props = connectionProps(env);

        String defaultGroupId = env.getProperty("spring.application.name", "scm") + "-group";
        String groupId = env.getProperty("spring.kafka.consumer.group-id", defaultGroupId);
        String offsetReset = env.getProperty("spring.kafka.consumer.auto-offset-reset", "earliest");

        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, offsetReset);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        return new DefaultKafkaConsumerFactory<>(props);
    }

    @Bean
    @ConditionalOnMissingBean
    public KafkaDeadLetters kafkaDeadLetters(Environment env) {
        return new KafkaDeadLetters(connectionProps(env));
    }

    /** Fixed name: a @KafkaListener uses the factory with exactly this name by default. */
    @Bean(name = "kafkaListenerContainerFactory")
    @ConditionalOnMissingBean(name = "kafkaListenerContainerFactory")
    public ConcurrentKafkaListenerContainerFactory<String, String> kafkaListenerContainerFactory(
            ConsumerFactory<String, String> consumerFactory, ObjectMapper objectMapper, Environment env,
            KafkaDeadLetters deadLetters) {
        ConcurrentKafkaListenerContainerFactory<String, String> factory = new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setMessageConverter(new StringJsonMessageConverter(objectMapper));
        factory.setCommonErrorHandler(new DefaultErrorHandler(deadLetters.recoverer(), retryBackOff(env)));
        return factory;
    }

    /**
     * How a failing record is retried before it goes to the dead-letter topic. Default: 6 retries, waiting
     * 1 s, 2 s, 4 s ... up to 30 s (about a minute in total), so a short outage of another service does not
     * lose the event.
     */
    static BackOff retryBackOff(Environment env) {
        int attempts = env.getProperty("scm.kafka.retry.attempts", Integer.class, 6);
        if (attempts <= 0) {
            return new FixedBackOff(0L, 0L); // no retries
        }
        long initialInterval = env.getProperty("scm.kafka.retry.initial-interval-ms", Long.class, 1000L);
        long maxInterval = env.getProperty("scm.kafka.retry.max-interval-ms", Long.class, 30000L);

        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(attempts);
        backOff.setInitialInterval(Math.max(1L, initialInterval));
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(Math.max(1L, maxInterval));
        return backOff;
    }

    /**
     * Settings every Kafka client of a service needs: the broker address (required) and a slow reconnect that
     * by default starts at 1 s and grows to 30 s. Kafka's own reconnect is so fast that the log fills with
     * "Broker may not be available" lines while the broker is down.
     */
    static Map<String, Object> connectionProps(Environment env) {
        Map<String, Object> props = new HashMap<>();
        props.put(CommonClientConfigs.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers(env));
        props.put(CommonClientConfigs.RECONNECT_BACKOFF_MS_CONFIG,
                env.getProperty("scm.kafka.reconnect-backoff-ms", Long.class, 1000L));
        props.put(CommonClientConfigs.RECONNECT_BACKOFF_MAX_MS_CONFIG,
                env.getProperty("scm.kafka.reconnect-backoff-max-ms", Long.class, 30000L));
        return props;
    }

    /**
     * Producer settings shared by the event producer and the dead-letter producer. The timeouts are short, so a
     * send fails within about ten seconds when Kafka is down (Kafka's defaults wait up to two minutes).
     */
    static Map<String, Object> producerProps(Map<String, Object> connectionProps) {
        Map<String, Object> props = new HashMap<>(connectionProps);
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 3000);
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 5000);
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 10000);
        props.put(ProducerConfig.ACKS_CONFIG, "all"); // every in-sync replica must confirm the record
        return props;
    }

    private static String bootstrapServers(Environment env) {
        String servers = env.getProperty("spring.kafka.bootstrap-servers");
        if (servers == null || servers.isBlank()) {
            throw new IllegalStateException("spring.kafka.bootstrap-servers is not configured: set the "
                    + "KAFKA_BOOTSTRAP_SERVERS environment variable (see .env.example)");
        }
        return servers;
    }
}
