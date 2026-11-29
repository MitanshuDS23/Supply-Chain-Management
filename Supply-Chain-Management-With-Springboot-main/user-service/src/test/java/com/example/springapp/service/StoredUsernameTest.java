package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.JwtService;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.UnauthorizedException;
import com.example.springapp.dto.AuthResponse;
import com.example.springapp.dto.LoginRequest;
import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.example.springapp.repositories.UsersRepo;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.example.springapp.service.TestFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * P1 (R-ID-case-a/b) on the real Spring Data JPA + Hibernate 6.1 stack. Unit tests have no MySQL, so the JDBC layer
 * is a small fake users table that matches usernames and e-mails in any casing, as MySQL's utf8mb4_0900_ai_ci does.
 * On such a database Hibernate's load by id (findById / em.find) hands back the casing that was ASKED for as the
 * entity id, while a query reads the id from the row; that is why every lookup by a client-supplied username goes
 * through findStoredById, and why user JSON and JWT subjects now carry the stored username.
 */
class StoredUsernameTest {

    private static final AuthUser MANAGER = TestFixtures.caller("manager", "MANAGER");
    private static final AuthUser ORDER_SERVICE = TestFixtures.caller("order-service", "SERVICE");

    private static FakeUsersTable db;
    private static SessionFactory sessionFactory;

    private final JwtService jwtService = TestFixtures.jwtService();
    private EntityManager em;
    private UsersRepo repo;
    private UsersService usersService;
    private AuthService authService;

    @BeforeAll
    static void bootHibernateOnTheFakeTable() {
        db = new FakeUsersTable();
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.temp.use_jdbc_metadata_defaults", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting("hibernate.jdbc.time_zone", "UTC")
                .applySetting("hibernate.connection.provider_class", db)
                .build();
        sessionFactory = new MetadataSources(registry).addAnnotatedClass(Users.class).buildMetadata()
                .buildSessionFactory();
    }

    @AfterAll
    static void close() {
        sessionFactory.close();
    }

    @BeforeEach
    void openTransaction() {
        db.clear();
        em = sessionFactory.createEntityManager();
        em.getTransaction().begin(); // as a request's transaction; login's targeted updates need one
        repo = new JpaRepositoryFactory(em).getRepository(UsersRepo.class);
        usersService = new UsersService(repo, TestFixtures.PASSWORDS);
        authService = new AuthService(repo, usersService, TestFixtures.PASSWORDS, jwtService,
                TestFixtures.lockout(Clock.fixed(NOW, ZoneOffset.UTC)), TestFixtures.BOOTSTRAP_ADMIN);
    }

    @AfterEach
    void rollback() {
        if (em.getTransaction().isActive()) {
            em.getTransaction().rollback();
        }
        em.close();
    }

    @Test
    void findByIdEchoesTheRequestedCasingWhileFindStoredByIdReturnsTheStoredUsername() {
        db.insert(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        assertThat(repo.findStoredById("BOB")).get().extracting(Users::getId).isEqualTo("bob");
        em.clear();
        // the root cause of R-ID-case-a/b: this is why findById is never used for client input
        assertThat(repo.findById("BOB")).get().extracting(Users::getId).isEqualTo("BOB");
    }

    @Test
    void getUserReturnsTheStoredUsernameWhateverCasingWasRequested() {
        db.insert(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        assertThat(usersService.get(MANAGER, "BOB").id()).isEqualTo("bob");
        assertThat(usersService.get(ORDER_SERVICE, "Bob").id()).isEqualTo("bob");
        assertThat(usersService.get(TestFixtures.caller("bob", "CUSTOMER"), "bOB").id()).isEqualTo("bob");
    }

    @Test
    void aLoginTypedInCapitalsIssuesTheStoredUsernameAsTokenSubject() {
        db.insert(TestFixtures.user("bob", Role.CUSTOMER, "Secret@123", true));

        AuthResponse res = authService.login(new LoginRequest("BOB", null, "Secret@123"));

        assertThat(res.user().id()).isEqualTo("bob");
        assertThat(jwtService.parse(res.token()).username()).isEqualTo("bob");
        assertThat(authService.me(TestFixtures.caller("BOB", "CUSTOMER")).id()).isEqualTo("bob");
        // the attempt reservation and the success record are both addressed to the stored username
        assertThat(db.updates()).hasSize(2).allSatisfy(update -> assertThat(update.id()).isEqualTo("bob"));
        assertThat(db.updates().get(0).sql()).startsWith("update users set locked_until=case");
        assertThat(db.updates().get(1).sql()).startsWith("update users set last_login_at=");
    }

    /** SEC-1: a deleted account is gone (404, 401 like an unknown one, no write) but its username stays taken. */
    @Test
    void aDeletedAccountIsGoneButItsUsernameStaysTakenInAnyCasing() {
        Users gone = TestFixtures.user("gone", Role.CUSTOMER, "Secret@123", true);
        gone.retire(NOW, TestFixtures.PASSWORDS.hash("Unusable@123"));
        db.insert(gone);

        assertThatThrownBy(() -> usersService.get(MANAGER, "GONE")).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> authService.login(new LoginRequest("GONE", null, "Secret@123")))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.BAD_CREDENTIALS);
        assertThatThrownBy(() -> authService.me(TestFixtures.caller("gone", "CUSTOMER")))
                .isInstanceOf(UnauthorizedException.class).hasMessage(AuthService.ACCOUNT_DELETED);
        assertThat(db.updates()).as("no reservation, no write for a deleted account").isEmpty();
        for (String id : List.of("gone", "GONE", "Gone")) {
            assertThatThrownBy(() -> usersService.registerAccount(id, "Heir", "heir@example.com", "Secret@123",
                    Role.CUSTOMER, true))
                    .as(id).isInstanceOf(ConflictException.class).hasMessage("Username '" + id + "' is already taken");
        }
    }

    // ------------------------------------------------------------------ the fake table

    /** One JDBC "database" holding a users table whose usernames and e-mails compare case-insensitively. */
    static final class FakeUsersTable implements ConnectionProvider {

        record Update(String sql, Object id) {
        }

        private static final Pattern ID_PARAMETER = Pattern.compile("(?:^|[\\s.(])id=\\?");

        private final List<Map<String, Object>> rows = new ArrayList<>();
        private final List<Update> updates = new ArrayList<>();

        void clear() {
            rows.clear();
            updates.clear();
        }

        List<Update> updates() {
            return updates;
        }

        void insert(Users u) {
            Map<String, Object> row = new HashMap<>();
            row.put("id", u.getId());
            row.put("created_at", u.getCreatedAt());
            row.put("deleted_at", u.getDeletedAt());
            row.put("email", u.getEmail());
            row.put("failed_login_attempts", u.getFailedLoginAttempts());
            row.put("full_name", u.getFullName());
            row.put("is_active", u.getIsActive());
            row.put("last_login_at", u.getLastLoginAt());
            row.put("locked_until", u.getLockedUntil());
            row.put("password", u.getPassword());
            row.put("role", u.getRole() == null ? null : u.getRole().name());
            row.put("supplier_id", u.getSupplierId());
            row.put("type", u.getType());
            row.put("version", 0L);
            rows.add(row);
        }

        /** SELECT by id (or by e-mail), entity or single columns or count(*); matching ignores case. */
        private List<List<Object>> select(String sql, Map<Integer, Object> params, List<String> labels) {
            String where = sql.substring(sql.indexOf(" where ") + 7);
            List<Map<String, Object>> hits = where.contains("email")
                    ? rows.stream().filter(r -> sameIgnoringCase(r.get("email"), params.get(1))).toList()
                    : rows.stream().filter(r -> sameIgnoringCase(r.get("id"), params.get(idParameter(sql)))).toList();
            String selectList = sql.substring("select ".length(), sql.indexOf(" from "));
            List<List<Object>> result = new ArrayList<>();
            if (selectList.contains("count(")) {
                labels.add("count");
                result.add(new ArrayList<>(List.of((long) hits.size())));
                return result;
            }
            List<String> columns = Arrays.stream(selectList.split(","))
                    .map(c -> c.trim().replaceFirst("^\\w+\\.", "")).toList();
            labels.addAll(columns);
            for (Map<String, Object> hit : hits) {
                List<Object> values = new ArrayList<>();
                columns.forEach(c -> values.add(hit.get(c)));
                result.add(values);
            }
            return result;
        }

        /** UPDATE: recorded with the username it addresses; counts the rows that username matches (any case). */
        private int update(String sql, Map<Integer, Object> params) {
            Object id = params.get(idParameter(sql));
            updates.add(new Update(sql, id));
            return (int) rows.stream().filter(r -> sameIgnoringCase(r.get("id"), id)).count();
        }

        private static int idParameter(String sql) {
            Matcher m = ID_PARAMETER.matcher(sql);
            if (!m.find()) {
                throw new IllegalStateException("fake table: no id parameter in " + sql);
            }
            return (int) sql.substring(0, m.end()).chars().filter(c -> c == '?').count();
        }

        private static boolean sameIgnoringCase(Object stored, Object requested) {
            return stored != null && requested != null && stored.toString().equalsIgnoreCase(requested.toString());
        }

        // -------------------------------------------------------------- JDBC proxies

        @Override
        public Connection getConnection() {
            boolean[] autoCommit = { true };
            Connection[] self = new Connection[1];
            self[0] = proxy(Connection.class, (p, m, a) -> switch (m.getName()) {
                case "prepareStatement" -> statement((String) a[0], self[0]);
                case "getAutoCommit" -> autoCommit[0];
                case "setAutoCommit" -> {
                    autoCommit[0] = (Boolean) a[0];
                    yield null;
                }
                case "isValid" -> true;
                case "getTransactionIsolation" -> Connection.TRANSACTION_REPEATABLE_READ;
                default -> defaultValue(m.getReturnType());
            });
            return self[0];
        }

        private PreparedStatement statement(String rawSql, Connection connection) {
            String sql = rawSql.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
            Map<Integer, Object> params = new HashMap<>();
            PreparedStatement[] self = new PreparedStatement[1];
            self[0] = proxy(PreparedStatement.class, (p, m, a) -> {
                String name = m.getName();
                if (name.startsWith("set") && a != null && a.length >= 2 && a[0] instanceof Integer index) {
                    params.put(index, name.equals("setNull") ? null : a[1]);
                    return null;
                }
                return switch (name) {
                    case "executeQuery" -> {
                        List<String> labels = new ArrayList<>();
                        List<List<Object>> result = select(sql, params, labels);
                        yield resultSet(labels, result, self[0]);
                    }
                    case "executeUpdate" -> update(sql, params);
                    case "getConnection" -> connection;
                    default -> defaultValue(m.getReturnType());
                };
            });
            return self[0];
        }

        private static ResultSet resultSet(List<String> labels, List<List<Object>> result,
                PreparedStatement statement) {
            int[] cursor = { -1 };
            boolean[] wasNull = { false };
            ResultSetMetaData metaData = proxy(ResultSetMetaData.class, (p, m, a) -> switch (m.getName()) {
                case "getColumnCount" -> labels.size();
                case "getColumnLabel", "getColumnName" -> labels.get((Integer) a[0] - 1);
                default -> defaultValue(m.getReturnType());
            });
            return proxy(ResultSet.class, (p, m, a) -> {
                String name = m.getName();
                if (name.startsWith("get") && a != null && a.length >= 1 && a[0] instanceof Integer column
                        && !name.equals("getMetaData")) {
                    Object value = result.get(cursor[0]).get(column - 1);
                    wasNull[0] = value == null;
                    Class<?> target = name.equals("getObject") && a.length == 2 && a[1] instanceof Class<?> c
                            ? c : m.getReturnType();
                    return convert(value, target);
                }
                return switch (name) {
                    case "next" -> ++cursor[0] < result.size();
                    case "wasNull" -> wasNull[0];
                    case "getMetaData" -> metaData;
                    case "getStatement" -> statement;
                    case "getType" -> ResultSet.TYPE_FORWARD_ONLY;
                    case "getConcurrency" -> ResultSet.CONCUR_READ_ONLY;
                    default -> defaultValue(m.getReturnType());
                };
            });
        }

        private static Object convert(Object value, Class<?> type) {
            if (value == null) {
                return defaultValue(type);
            }
            if (value instanceof Instant instant) {
                if (type == Timestamp.class || type == Object.class) {
                    return Timestamp.from(instant);
                }
                if (type == OffsetDateTime.class) {
                    return instant.atOffset(ZoneOffset.UTC);
                }
                if (type == LocalDateTime.class) {
                    return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
                }
            }
            if (value instanceof Boolean flag && type != Boolean.class && type != boolean.class
                    && type != Object.class) {
                value = flag ? 1 : 0;
            }
            if (type == boolean.class || type == Boolean.class) {
                return value instanceof Boolean ? value : ((Number) value).intValue() != 0;
            }
            if (type == int.class || type == Integer.class) {
                return ((Number) value).intValue();
            }
            if (type == long.class || type == Long.class) {
                return ((Number) value).longValue();
            }
            if (type == short.class || type == Short.class) {
                return ((Number) value).shortValue();
            }
            if (type == byte.class || type == Byte.class) {
                return ((Number) value).byteValue();
            }
            if (type == String.class) {
                return value.toString();
            }
            if (type.isInstance(value)) {
                return value;
            }
            throw new IllegalStateException("fake table cannot read " + value.getClass() + " as " + type);
        }

        private static Object defaultValue(Class<?> type) {
            if (type == boolean.class) {
                return Boolean.FALSE;
            }
            if (type == int.class) {
                return Integer.valueOf(0);
            }
            if (type == long.class) {
                return Long.valueOf(0);
            }
            if (type == short.class) {
                return Short.valueOf((short) 0);
            }
            if (type == byte.class) {
                return Byte.valueOf((byte) 0);
            }
            if (type == float.class) {
                return Float.valueOf(0);
            }
            if (type == double.class) {
                return Double.valueOf(0);
            }
            return null;
        }

        @SuppressWarnings("unchecked")
        private static <T> T proxy(Class<T> type, InvocationHandler handler) {
            return (T) Proxy.newProxyInstance(StoredUsernameTest.class.getClassLoader(), new Class<?>[] { type },
                    (p, m, a) -> switch (m.getName()) {
                        case "toString" -> "fake " + type.getSimpleName();
                        case "hashCode" -> System.identityHashCode(p);
                        case "equals" -> p == a[0];
                        default -> handler.invoke(p, m, a);
                    });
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
}
