package com.example.springapp.config;

import com.example.springapp.models.Product;
import com.example.springapp.service.ProductService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.cache.CacheProperties;
import org.springframework.boot.autoconfigure.cache.RedisCacheManagerBuilderCustomizer;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializationContext.SerializationPair;

/**
 * Turns on the product cache. spring.cache.type chooses where it lives: "simple" (in memory, the default)
 * or "redis". The order number on EnableCaching puts the cache around the database transaction, so an entry
 * is removed only after the commit. If it were removed earlier, a parallel request could cache the old row again.
 */
@Configuration
@EnableCaching(order = Ordered.LOWEST_PRECEDENCE - 10)
public class CacheConfig implements CachingConfigurer {

    /** From CachingConfigurer: every cache error goes to this handler, which only logs it. */
    @Override
    public CacheErrorHandler errorHandler() {
        return new FallThroughCacheErrorHandler();
    }

    /** Only used with spring.cache.type=redis: stores the products as JSON. */
    @Bean
    public RedisCacheManagerBuilderCustomizer productCacheJsonSerialization(
            ObjectProvider<CacheProperties> cacheProperties) {
        return builder -> {
            // the spring.cache.* settings, or the defaults
            CacheProperties properties = cacheProperties.getIfAvailable();
            if (properties == null) {
                properties = new CacheProperties();
            }
            RedisCacheConfiguration configuration = productCacheConfiguration(properties.getRedis());
            builder.withCacheConfiguration(ProductService.CACHE, configuration);
        };
    }

    /**
     * Spring Boot does not apply spring.cache.redis.* (TTL, key prefix, null values) to a cache with its own
     * settings, so that is done here by hand.
     */
    static RedisCacheConfiguration productCacheConfiguration(CacheProperties.Redis redis) {
        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .serializeValuesWith(SerializationPair.fromSerializer(productSerializer()));
        // each call returns a new copy, so we keep the result
        if (redis.getTimeToLive() != null) {
            config = config.entryTtl(redis.getTimeToLive());
        }
        if (redis.getKeyPrefix() != null) {
            config = config.prefixCacheNameWith(redis.getKeyPrefix());
        }
        if (!redis.isCacheNullValues()) {
            config = config.disableCachingNullValues();
        }
        if (!redis.isUseKeyPrefix()) {
            config = config.disableKeyPrefix();
        }
        return config;
    }

    /** A Product as JSON. Reading can only ever produce a Product, never another class. */
    public static Jackson2JsonRedisSerializer<Product> productSerializer() {
        ObjectMapper mapper = JsonMapper.builder()
                // dates as text ("2026-11-16T10:15:30"), not as an array of numbers
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                // entries written by a newer instance (extra fields) must still be readable during a rollout
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        return new Jackson2JsonRedisSerializer<>(mapper, Product.class);
    }
}
