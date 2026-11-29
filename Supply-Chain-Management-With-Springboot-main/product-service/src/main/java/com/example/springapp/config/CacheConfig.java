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
 * Turns on the product cache. {@code spring.cache.type} chooses where it lives: "simple" (in memory, the
 * default) or "redis".
 * <ul>
 * <li>The cache is cleared only after the database transaction has committed (that is what the order
 * number below does), so an old value is never cached again by a request running at the same moment.</li>
 * <li>A cache problem never fails a request, see {@link FallThroughCacheErrorHandler}.</li>
 * <li>In Redis the products are stored as plain JSON.</li>
 * </ul>
 */
@Configuration
@EnableCaching(order = Ordered.LOWEST_PRECEDENCE - 10)
public class CacheConfig implements CachingConfigurer {

    @Override
    public CacheErrorHandler errorHandler() {
        return new FallThroughCacheErrorHandler();
    }

    /** Only used when the cache is Redis (spring.cache.type=redis): store products as JSON. */
    @Bean
    public RedisCacheManagerBuilderCustomizer productCacheJsonSerialization(
            ObjectProvider<CacheProperties> cacheProperties) {
        return builder -> {
            CacheProperties.Redis redisSettings = cacheProperties.getIfAvailable(CacheProperties::new).getRedis();
            builder.withCacheConfiguration(ProductService.CACHE, productCacheConfiguration(redisSettings));
        };
    }

    /** The Redis cache settings from application.properties (TTL, key prefix, null values) plus the JSON format. */
    static RedisCacheConfiguration productCacheConfiguration(CacheProperties.Redis redis) {
        RedisCacheConfiguration config = RedisCacheConfiguration.defaultCacheConfig()
                .serializeValuesWith(SerializationPair.fromSerializer(productSerializer()));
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

    /** Reads and writes a Product as JSON. It can only ever produce a Product, never another class. */
    public static Jackson2JsonRedisSerializer<Product> productSerializer() {
        ObjectMapper mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                // entries written by a newer instance (extra fields) must still be readable during a rollout
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
        return new Jackson2JsonRedisSerializer<>(mapper, Product.class);
    }
}
