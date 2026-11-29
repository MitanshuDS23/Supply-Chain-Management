package com.example.springapp.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.UUID;

/**
 * A user account (table "users"). The username is the primary key. The password column holds a BCrypt hash
 * (a plain-text value from old data is replaced by its hash at the next successful login). The entity is never
 * returned as JSON: controllers return {@code UserResponse}, which has no password.
 *
 * <p>Because we set the id ourselves, Spring Data cannot tell a new user from an existing one and would overwrite
 * an existing row with the same id. {@link Persistable#isNew()} tells it: a new user is always inserted, so a
 * duplicate username fails instead of replacing the other account.
 *
 * <p>{@code @Version} protects against lost updates: when two requests save the same account at the same time,
 * the second save fails with 409 instead of overwriting the first. Login never saves this entity; it runs the
 * small UPDATE queries in {@code UsersRepo} (last login, lockout counters, password re-hash, role).
 * {@code @DynamicUpdate} makes each UPDATE write only the columns that changed, so an administrator's save does
 * not overwrite the columns that login keeps up to date.
 *
 * <p>Deleting an account does not remove the row, it "retires" it ({@link #retire}). The username can then never
 * be given to someone else, in any casing, because orders, shipments, invoices and notifications still refer to
 * it. Everywhere else a {@link #retired()} account is treated as if it did not exist.
 */
@Entity
@Table(name = "users")
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
public class Users implements Persistable<String> {

    /** A retired account gets the placeholder email "deleted+&lt;uuid&gt;@invalid", which is never a real address. */
    public static final String RETIRED_EMAIL_PREFIX = "deleted+";
    public static final String RETIRED_EMAIL_DOMAIN = "@invalid";

    @Id
    @Column(name = "id", length = 50, nullable = false, updatable = false)
    private String id;

    @Column(name = "full_name", length = 100)
    private String fullName;

    @Column(name = "email", unique = true, nullable = false)
    private String email;

    @Column(name = "password", nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 32)
    private Role role;

    /** The role once more in lower case, kept for older clients (see {@link #setRole}). */
    @Column(name = "type", length = 32)
    private String type;

    @Column(name = "is_active")
    private Boolean isActive = Boolean.TRUE;

    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    /** For SUPPLIER accounts: the supplier record (product-service) this login represents. */
    @Column(name = "supplier_id", length = 50)
    private String supplierId;

    /** Failed logins in a row since the last successful one (null = none). Used by the login lockout. */
    @Column(name = "failed_login_attempts")
    private Integer failedLoginAttempts;

    /** Logins are refused with 429 until this instant (null = not locked). */
    @Column(name = "locked_until")
    private Instant lockedUntil;

    /** When the account was deleted (retired); null = not deleted. A retired account is never enabled again. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** Version number for the lost-update check; Hibernate increases it on every update. Old rows start at 0. */
    @Version
    @Column(name = "version", nullable = false, columnDefinition = "bigint not null default 0")
    @Setter(AccessLevel.NONE)
    private long version;

    /** True until the row has been inserted or loaded; this is what {@link #isNew()} answers. Not a column. */
    @Transient
    @Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private boolean newEntity = true;

    public Users(String id, String fullName, String email, String passwordHash, Role role) {
        this.id = id;
        this.fullName = fullName;
        this.email = email;
        this.password = passwordHash;
        setRole(role);
        this.isActive = Boolean.TRUE;
    }

    /** Sets the role and updates the old {@code type} column to match it. */
    public void setRole(Role role) {
        this.role = role;
        this.type = role == null ? null : role.legacyType();
    }

    /** The role of the account; a row from before roles existed has only its old type, which is mapped to a role. */
    public Role effectiveRole() {
        return role != null ? role : Role.fromLegacyType(type);
    }

    /** An account is active unless it was explicitly disabled (no value counts as active). */
    public boolean active() {
        return !Boolean.FALSE.equals(isActive);
    }

    /** Whether the account was deleted: it is then treated as if it did not exist, but its username stays taken. */
    public boolean retired() {
        return deletedAt != null;
    }

    /**
     * Deletes the account by retiring it. The username (primary key) stays, so it can never be registered again.
     * Nobody can log in any more: the account is inactive, gets a password nobody knows and loses its lockout
     * state. The email is replaced by a unique placeholder so that the real address can be registered again,
     * and the link to a supplier is removed.
     */
    public void retire(Instant at, String unusablePasswordHash) {
        this.deletedAt = at;
        this.isActive = Boolean.FALSE;
        this.password = unusablePasswordHash;
        this.email = RETIRED_EMAIL_PREFIX + UUID.randomUUID() + RETIRED_EMAIL_DOMAIN;
        this.supplierId = null;
        this.failedLoginAttempts = 0;
        this.lockedUntil = null;
    }

    @Override
    public boolean isNew() {
        return newEntity;
    }

    /** Fills in missing values before the row is written. */
    @PrePersist
    @PreUpdate
    void beforeSave() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
        if (isActive == null) {
            isActive = !retired(); // a retired account is never re-enabled
        }
        if (role != null) {
            type = role.legacyType();
        }
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.newEntity = false;
    }
}
