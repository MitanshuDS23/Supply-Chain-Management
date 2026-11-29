package com.example.springapp.models;

import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.boot.Metadata;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.mapping.Column;
import org.hibernate.mapping.PersistentClass;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hibernate mapping of the entities, built without a database: optimistic locking (DATA-5) and the
 * repositories' JPQL, which Spring Data would otherwise only validate at application start-up.
 */
class PersistenceMappingTest {

    private static StandardServiceRegistry registry;
    private static Metadata metadata;
    private static SessionFactory sessionFactory;

    @BeforeAll
    static void bootHibernateWithoutADatabase() {
        registry = new StandardServiceRegistryBuilder()
                .applySetting(AvailableSettings.DIALECT, MySQLDialect.class.getName())
                .applySetting("hibernate.temp.use_jdbc_metadata_defaults", "false")
                .build();
        metadata = new MetadataSources(registry)
                .addAnnotatedClass(Product.class)
                .addAnnotatedClass(Supplier.class)
                .buildMetadata();
        sessionFactory = metadata.buildSessionFactory();
    }

    @AfterAll
    static void shutDown() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
        StandardServiceRegistryBuilder.destroy(registry);
    }

    @ParameterizedTest
    @ValueSource(classes = { Product.class, Supplier.class })
    void isOptimisticallyLockedWithAZeroDefaultForExistingRows(Class<?> entity) throws Exception {
        PersistentClass binding = metadata.getEntityBinding(entity.getName());

        assertThat(binding.isVersioned()).isTrue();
        assertThat(binding.getVersion().getName()).isEqualTo("version");
        assertThat(entity.getDeclaredField("version").getType()).isEqualTo(long.class);
        Column column = binding.getVersion().getColumns().get(0);
        assertThat(column.isNullable()).isFalse();
        assertThat(column.getSqlType()).isEqualTo("bigint not null default 0");
        // UPDATEs only write the changed columns (plus the version check)
        assertThat(binding.useDynamicUpdate()).isTrue();
    }

    @Test
    void repositoryQueriesAreValidAgainstTheMapping() {
        List<Method> queries = Stream.of(ProductRepository.class, SupplierRepository.class)
                .flatMap(repository -> Arrays.stream(repository.getDeclaredMethods()))
                .filter(method -> method.isAnnotationPresent(Query.class))
                .toList();
        assertThat(queries).hasSize(3);

        try (Session session = sessionFactory.openSession()) {
            for (Method method : queries) {
                String jpql = method.getAnnotation(Query.class).value();
                if (method.isAnnotationPresent(Modifying.class)) {
                    session.createMutationQuery(jpql);
                } else {
                    session.createSelectionQuery(jpql);
                }
            }
        }
    }

    @Test
    void supplierRenamePropagationBumpsTheProductVersion() throws Exception {
        String jpql = ProductRepository.class.getMethod("updateSupplierName", String.class, String.class)
                .getAnnotation(Query.class).value();

        assertThat(jpql).contains("p.version = p.version + 1");
    }
}
