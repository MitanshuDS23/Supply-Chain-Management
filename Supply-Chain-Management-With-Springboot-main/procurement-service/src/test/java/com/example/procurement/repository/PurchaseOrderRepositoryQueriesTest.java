package com.example.procurement.repository;

import com.example.procurement.domain.PurchaseOrder;
import com.example.procurement.domain.PurchaseOrderItem;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.cfg.Configuration;
import org.hibernate.dialect.MySQLDialect;
import org.hibernate.query.spi.SqmQuery;
import org.hibernate.query.sqm.tree.select.SqmSelectStatement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spring Data validates the repository's JPQL when the repository is created, so a broken query only shows up
 * when the service starts. This parses and type-checks every query with Hibernate (MySQL dialect), without a
 * database connection.
 */
class PurchaseOrderRepositoryQueriesTest {

    private static SessionFactory sessionFactory;

    @BeforeAll
    static void bootHibernateWithoutADatabase() {
        // Outside Spring, logback runs unconfigured (DEBUG) and Hibernate would log its whole boot.
        if (LoggerFactory.getLogger("org.hibernate") instanceof ch.qos.logback.classic.Logger hibernateLog) {
            hibernateLog.setLevel(ch.qos.logback.classic.Level.WARN);
        }
        sessionFactory = new Configuration()
                .addAnnotatedClass(PurchaseOrder.class)
                .addAnnotatedClass(PurchaseOrderItem.class)
                .setProperty(AvailableSettings.DIALECT, MySQLDialect.class.getName())
                .setProperty("hibernate.temp.use_jdbc_metadata_defaults", "false")
                .buildSessionFactory();
    }

    @AfterAll
    static void close() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
    }

    static Stream<Arguments> queries() {
        return Arrays.stream(PurchaseOrderRepository.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(Query.class))
                .map(m -> Arguments.of(m.getName(), m.getAnnotation(Query.class).value()));
    }

    private static String queryOf(String methodName) {
        return Arrays.stream(PurchaseOrderRepository.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(methodName))
                .map(m -> m.getAnnotation(Query.class).value())
                .findFirst().orElseThrow();
    }

    @Test
    void repositoryDeclaresTheQueriesUnderTest() {
        assertThat(queries()).hasSizeGreaterThanOrEqualTo(6);
        assertThat(Arrays.stream(PurchaseOrderRepository.class.getDeclaredMethods()).map(Method::getName))
                .contains("sumOpenValue", "countOpenOrdersForProduct", "existsOpenOrderForProduct");
    }

    /** The Java type Hibernate infers for the (single) selection of the query. */
    private static Class<?> selectionType(String jpql) {
        try (Session session = sessionFactory.openSession()) {
            SqmQuery query = (SqmQuery) session.createSelectionQuery(jpql);
            return ((SqmSelectStatement<?>) query.getSqmStatement()).getSelection().getJavaType();
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("queries")
    void everyQueryIsValidJpql(String method, String jpql) {
        try (Session session = sessionFactory.openSession()) {
            assertThatCode(() -> session.createSelectionQuery(jpql)).as(method).doesNotThrowAnyException();
        }
    }

    @Test
    void anUnknownAttributeIsRejected() {
        try (Session session = sessionFactory.openSession()) {
            assertThatThrownBy(() -> session.createSelectionQuery("select sum(i.nope) from PurchaseOrder po join po.items i"))
                    .isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("nope");
        }
    }

    @Test
    void openValueIsADecimalAmountComputedPerLine() {
        String jpql = queryOf("sumOpenValue");
        assertThat(jpql).contains("(i.quantity - i.receivedQuantity) * i.unitCost").contains("join po.items i");
        assertThat(selectionType(jpql)).isEqualTo(BigDecimal.class);
    }

    @Test
    void openCountIsALong() {
        assertThat(selectionType(queryOf("countOpenOrdersForProduct"))).isEqualTo(Long.class);
    }
}
