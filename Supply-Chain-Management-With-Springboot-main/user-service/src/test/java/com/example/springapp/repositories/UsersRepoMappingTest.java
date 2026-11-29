package com.example.springapp.repositories;

import com.example.springapp.models.Users;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.lang.reflect.Method;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots Hibernate with the real Users mapping but without a database (MySQL dialect, no JDBC metadata),
 * so the repository's queries are checked the way Spring Data checks them at start-up. A statement inspector
 * captures the SQL Hibernate generates for a query and stops before a connection would be needed.
 */
class UsersRepoMappingTest {

    private static SessionFactory sessionFactory;

    /** A do-nothing JDBC connection for transactions; no statement reaches it (the inspector stops first). */
    static final class NoDatabase implements ConnectionProvider {
        @Override
        public Connection getConnection() {
            return Mockito.mock(Connection.class);
        }

        @Override
        public void closeConnection(Connection connection) {
        }

        @Override
        public boolean supportsAggressiveRelease() {
            return false;
        }

        @Override
        public boolean isUnwrappableAs(Class<?> unwrapType) {
            return false;
        }

        @Override
        public <T> T unwrap(Class<T> unwrapType) {
            throw new UnsupportedOperationException();
        }
    }

    /** Thrown by the statement inspector: carries the SQL that would have been sent to MySQL. */
    static final class CapturedSql extends RuntimeException {
        final String sql;

        CapturedSql(String sql) {
            super(sql, null, false, false);
            this.sql = sql;
        }
    }

    @BeforeAll
    static void bootHibernateWithoutADatabase() {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.temp.use_jdbc_metadata_defaults", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting("hibernate.connection.provider_class", new NoDatabase())
                .applySetting("hibernate.session_factory.statement_inspector", (StatementInspector) sql -> {
                    throw new CapturedSql(sql);
                })
                .build();
        sessionFactory = new MetadataSources(registry).addAnnotatedClass(Users.class).buildMetadata()
                .buildSessionFactory();
    }

    @AfterAll
    static void close() {
        sessionFactory.close();
    }

    @Test
    void everyRepositoryQueryIsValidAgainstTheMapping() {
        EntityManager em = sessionFactory.createEntityManager();
        try {
            // creating the repository validates each @Query and derived query, as at application start-up
            assertThat(new JpaRepositoryFactory(em).getRepository(UsersRepo.class)).isNotNull();
        } finally {
            em.close();
        }
    }

    /** DATA-1: stale admin/profile writes fail (409) and an UPDATE only writes the columns it changed. */
    @Test
    void usersAreVersionedAndUpdateOnlyChangedColumns() {
        EntityPersister persister = sessionFactory.unwrap(SessionFactoryImplementor.class).getRuntimeMetamodels()
                .getMappingMetamodel().getEntityDescriptor(Users.class);

        assertThat(persister.isVersioned()).isTrue();
        assertThat(persister.getPropertyNames()[persister.getVersionProperty()]).isEqualTo("version");
        assertThat(persister.getEntityMetamodel().isDynamicUpdate()).isTrue();
    }

    /** DATA-1: login's updates never write role, active flag or password except where guarded. */
    @Test
    void loginUpdatesWriteOnlyTheirOwnColumns() {
        assertThat(assigned("recordSuccessfulLogin"))
                .containsExactlyInAnyOrder("lastLoginAt", "failedLoginAttempts", "lockedUntil");
        assertThat(where("recordSuccessfulLogin")).contains("u.deletedAt is null");
        // SEC-5: lockedUntil FIRST - MySQL's SET list sees values already assigned, so the CASE must read the old count
        assertThat(assigned("reserveLoginAttempt")).containsExactly("lockedUntil", "failedLoginAttempts");
        assertThat(where("reserveLoginAttempt"))
                .contains("u.deletedAt is null")
                .contains("(u.lockedUntil is null or u.lockedUntil <= :now)");
        assertThat(assigned("upgradeLegacyPassword")).containsExactly("password");
        assertThat(where("upgradeLegacyPassword")).contains("u.password = :oldStored");
        assertThat(assigned("backfillRole")).containsExactlyInAnyOrder("role", "type");
        assertThat(where("backfillRole")).contains("u.role is null");
    }

    /** SEC-1: retired rows never count as the remaining active admin. */
    @Test
    void retiredAccountsNeverCountAsActiveAdmins() {
        assertThat(jpql("lockActiveByRole")).contains("u.isActive = true").contains("u.deletedAt is null");
    }

    /** P1: the stored-id lookup is a query (the entity id is read from the row), not a load by id. */
    @Test
    void theStoredIdLookupSelectsTheIdColumnFromTheRow() {
        String sql = sqlOf(em -> em.createQuery(jpql("findStoredById"), Users.class).setParameter("id", "BOB")
                .getResultList());

        assertThat(normalized(sql)).matches("select .*\\bid\\b.* from users \\w+ where \\w+\\.id=\\?");
    }

    /**
     * SEC-5: one UPDATE statement both counts the attempt and sets the lock, and the SQL sent to MySQL assigns
     * locked_until before failed_login_attempts, so the CASE compares the count from before this attempt.
     */
    @Test
    void theReservationIsOneStatementThatAssignsTheLockBeforeTheCounter() {
        Instant now = Instant.parse("2026-11-16T10:00:00Z");
        String sql = sqlOf(em -> em.createQuery(jpql("reserveLoginAttempt")).setParameter("id", "bob")
                .setParameter("now", now).setParameter("maxFailures", 5).setParameter("until", now.plusSeconds(300))
                .executeUpdate());

        String update = normalized(sql);
        assertThat(update).startsWith("update users ");
        String set = update.substring(update.indexOf(" set ") + 5, update.indexOf(" where "));
        assertThat(set).matches("(\\w+\\.)?locked_until=case when .*failed_login_attempts.*>=\\? then \\? "
                + "else (\\w+\\.)?locked_until end,(\\w+\\.)?failed_login_attempts=.*failed_login_attempts.*\\+1\\)?");
        assertThat(update.substring(update.indexOf(" where ")))
                .contains("deleted_at is null")
                .containsPattern("locked_until is null or (\\w+\\.)?locked_until<=\\?");
    }

    /** SEC-1: the user listing's filter is evaluated by the database as "deleted_at is null". */
    @Test
    void theListingFilterLeavesRetiredRowsOut() {
        String sql = sqlOf(em -> {
            CriteriaBuilder cb = em.getCriteriaBuilder();
            CriteriaQuery<Users> query = cb.createQuery(Users.class);
            Root<Users> root = query.from(Users.class);
            query.where(UserSpecifications.notRetired().toPredicate(root, query, cb));
            em.createQuery(query).getResultList();
        });

        assertThat(normalized(sql)).containsPattern("where \\w+\\.deleted_at is null$");
    }

    /** The SQL statement {@code work} makes Hibernate prepare, inside a transaction (as the repository runs it). */
    private static String sqlOf(Consumer<EntityManager> work) {
        EntityManager em = sessionFactory.createEntityManager();
        try {
            em.getTransaction().begin();
            work.accept(em);
        } catch (CapturedSql captured) {
            return captured.sql;
        } finally {
            if (em.getTransaction().isActive()) {
                em.getTransaction().rollback();
            }
            em.close();
        }
        throw new AssertionError("no SQL statement was prepared");
    }

    private static String normalized(String sql) {
        return sql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    private static String jpql(String method) {
        Method m = Arrays.stream(UsersRepo.class.getDeclaredMethods())
                .filter(x -> x.getName().equals(method)).findFirst().orElseThrow();
        return m.getAnnotation(Query.class).value();
    }

    private static List<String> assigned(String method) {
        String q = jpql(method);
        String set = q.substring(q.indexOf(" set ") + 5, q.indexOf(" where "));
        Matcher m = Pattern.compile("u\\.(\\w+)\\s*=").matcher(set);
        List<String> attributes = new ArrayList<>();
        while (m.find()) {
            attributes.add(m.group(1));
        }
        return attributes;
    }

    private static String where(String method) {
        String q = jpql(method);
        return q.substring(q.indexOf(" where "));
    }
}
