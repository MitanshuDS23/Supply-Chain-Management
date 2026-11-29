package com.example.springapp.config;

import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProcurementClient;
import com.example.springapp.dto.ProductUpdateRequest;
import com.example.springapp.dto.SupplierUpdateRequest;
import com.example.springapp.events.ProductEventPublisher;
import com.example.springapp.models.Product;
import com.example.springapp.models.Supplier;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import com.example.springapp.service.ProductService;
import com.example.springapp.service.SupplierService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.cache.RedisCache;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.JdkSerializationRedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Cache wiring of product-service without a Redis server: in Redis mode the connection factory fails every
 * call, exactly like an outage (OPS-7), and cached products are typed JSON, never JDK-serialized (SEC-11).
 */
class CacheConfigTest {

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final SupplierRepository supplierRepository = mock(SupplierRepository.class);
    private final RedisConnectionFactory downRedis = mock(RedisConnectionFactory.class);

    @BeforeEach
    void redisIsDown() {
        when(downRedis.getConnection()).thenThrow(new RedisConnectionFailureException("Unable to connect to Redis"));
    }

    private ApplicationContextRunner runner(String cacheType) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(CacheAutoConfiguration.class))
                .withUserConfiguration(CacheConfig.class)
                .withBean(RedisConnectionFactory.class, () -> downRedis)
                .withBean(ProductService.class, () -> new ProductService(productRepository, supplierRepository,
                        mock(InventoryClient.class), mock(ProcurementClient.class), mock(ProductEventPublisher.class),
                        mock(PlatformTransactionManager.class)))
                .withBean(SupplierService.class, () -> new SupplierService(supplierRepository, productRepository))
                .withPropertyValues("spring.cache.type=" + cacheType, "spring.cache.cache-names=products",
                        "spring.cache.redis.time-to-live=7m");
    }

    private static Product sample() {
        Product p = new Product();
        p.setId(7L);
        p.setName("Milk");
        p.setPrice(new BigDecimal("2.50"));
        p.setCategory("Dairy");
        p.setDescription("Fresh milk");
        p.setBarcode("111");
        p.setSupplierId("SUP-1001");
        p.setSupplierName("Acme");
        p.setQuantity(40);
        p.setCreatedDate(LocalDateTime.of(2026, 11, 16, 10, 15, 30, 123_456_000));
        p.setUpdatedDate(LocalDateTime.of(2026, 11, 16, 11, 0));
        ReflectionTestUtils.setField(p, "version", 3L);
        return p;
    }

    @Test
    void productJsonRoundTripKeepsEveryField() {
        Jackson2JsonRedisSerializer<Product> serializer = CacheConfig.productSerializer();
        Product product = sample();

        byte[] bytes = serializer.serialize(product);
        Product copy = serializer.deserialize(bytes);

        assertThat(new String(bytes, StandardCharsets.UTF_8))
                .startsWith("{")
                .contains("\"name\":\"Milk\"", "\"version\":3", "\"createdDate\":\"2026-11-16T10:15:30.123456\"")
                .doesNotContain("@class");
        assertThat(copy).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(product);
        assertThat(copy.getVersion()).isEqualTo(3L);
    }

    @Test
    void cachedEntriesCanOnlyEverBecomeProducts() {
        Jackson2JsonRedisSerializer<Product> serializer = CacheConfig.productSerializer();

        // a JDK-serialized payload (e.g. a planted gadget chain) is not deserialized: it does not even parse
        byte[] jdk = new JdkSerializationRedisSerializer().serialize(new ArrayList<>(List.of("x")));
        assertThatThrownBy(() -> serializer.deserialize(jdk)).isInstanceOf(SerializationException.class);

        // type hints in the JSON are ignored: the target type is fixed
        Product forged = serializer.deserialize(
                "{\"@class\":\"java.net.URL\",\"id\":5,\"name\":\"Tea\",\"extra\":1}".getBytes(StandardCharsets.UTF_8));
        assertThat(forged).isExactlyInstanceOf(Product.class);
        assertThat(forged.getName()).isEqualTo("Tea");
    }

    @Test
    void redisModeStoresProductsAsJsonWithTheConfiguredTtl() {
        runner("redis").run(context -> {
            assertThat(context).hasNotFailed();
            CacheManager cacheManager = context.getBean(CacheManager.class);
            assertThat(cacheManager).isInstanceOf(RedisCacheManager.class);

            RedisCacheConfiguration config = ((RedisCache) cacheManager.getCache("products")).getCacheConfiguration();
            assertThat(config.getTtl()).isEqualTo(Duration.ofMinutes(7));
            assertThat(config.getKeyPrefixFor("products")).isEqualTo("products::");

            ByteBuffer written = config.getValueSerializationPair().write(sample());
            assertThat(StandardCharsets.UTF_8.decode(written.duplicate()).toString())
                    .startsWith("{").contains("\"id\":7", "\"name\":\"Milk\"").doesNotContain("@class");
            assertThat(config.getValueSerializationPair().read(written))
                    .isInstanceOf(Product.class)
                    .extracting("name").isEqualTo("Milk");
        });
    }

    @Test
    void redisOutageFallsThroughToTheDatabase() {
        Product product = sample();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(productRepository.saveAndFlush(product)).thenReturn(product);
        Supplier supplier = new Supplier();
        supplier.setId("SUP-1001");
        supplier.setName("Acme");
        when(supplierRepository.findById("SUP-1001")).thenReturn(Optional.of(supplier));
        when(supplierRepository.saveAndFlush(supplier)).thenReturn(supplier);

        runner("redis").run(context -> {
            ProductService products = context.getBean(ProductService.class);

            // cache get + put fail: both lookups are served from the database
            assertThat(products.getProductById(7L)).isSameAs(product);
            assertThat(products.getProductById(7L)).isSameAs(product);
            verify(productRepository, times(2)).findById(7L);

            // the eviction after an update fails too, but the update is not affected
            Product updated = products.updateProduct(7L,
                    new ProductUpdateRequest(null, new BigDecimal("3.10"), null, null, null, null, null));
            assertThat(updated.getPrice()).isEqualByComparingTo("3.10");

            // a supplier rename clears the whole product cache: tolerated as well
            Supplier renamed = context.getBean(SupplierService.class).updateSupplier("SUP-1001",
                    new SupplierUpdateRequest("Acme Foods", null, null, null, null, null));
            assertThat(renamed.getName()).isEqualTo("Acme Foods");

            // get, put, get, put, evict, clear: every cache operation went to the (dead) Redis
            verify(downRedis, atLeast(6)).getConnection();
        });
    }

    @Test
    void simpleModeStillCachesInMemory() {
        when(productRepository.findById(7L)).thenReturn(Optional.of(sample()));

        runner("simple").run(context -> {
            assertThat(context.getBean(CacheManager.class)).isInstanceOf(ConcurrentMapCacheManager.class);
            ProductService products = context.getBean(ProductService.class);

            products.getProductById(7L);
            products.getProductById(7L);

            verify(productRepository, times(1)).findById(7L);
            verifyNoInteractions(downRedis);
        });
    }

    @Test
    void errorHandlerLogsWithTheCauseAndNeverRethrows() {
        FallThroughCacheErrorHandler handler = new FallThroughCacheErrorHandler();
        Cache cache = new ConcurrentMapCache("products");
        RuntimeException failure = new RedisConnectionFailureException("Unable to connect to Redis",
                new IOException("Connection refused"));

        assertThatCode(() -> {
            handler.handleCacheGetError(failure, cache, 7L);
            handler.handleCachePutError(failure, cache, 7L, sample());
            handler.handleCacheEvictError(failure, cache, 7L);
            handler.handleCacheClearError(failure, cache);
        }).doesNotThrowAnyException();
        assertThat(FallThroughCacheErrorHandler.describe(failure))
                .contains("Unable to connect to Redis").contains("Connection refused");
    }
}
