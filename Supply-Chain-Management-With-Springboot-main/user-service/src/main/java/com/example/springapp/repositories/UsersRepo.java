package com.example.springapp.repositories;

import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Database access for the users table. The database compares usernames (the primary key) without looking at
 * upper/lower case.
 *
 * <p>To find an account by a username that a client typed, always use {@link #findStoredById} and never
 * findById: findById gives the entity the id in the casing that was asked for ("BOB"), while a query reads it
 * from the row ("bob"). User JSON and tokens must carry the username as it is stored.
 */
public interface UsersRepo extends JpaRepository<Users, String>, JpaSpecificationExecutor<Users> {

    /** The account with this username in any casing (retired ones included), carrying the stored username. */
    @Query("select u from Users u where u.id = :id")
    Optional<Users> findStoredById(@Param("id") String id);

    Optional<Users> findByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByEmailIgnoreCaseAndIdNot(String email, String id);

    /**
     * Reads and locks (SELECT ... FOR UPDATE) every active, not retired account with the given role. Used before
     * a change that could remove the last active ADMIN, so that two requests at the same moment cannot both pass
     * the "another active admin remains" check.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from Users u where u.role = :role and u.isActive = true and u.deletedAt is null")
    List<Users> lockActiveByRole(@Param("role") Role role);

    /** Rows created before roles existed (only the old "type" column is set). */
    List<Users> findByRoleIsNull();

    // ------------------------------------------------------------------ updates used by login
    // Login never saves the whole entity. Each of these queries changes only its own columns, so a deactivation,
    // role change or password reset that an administrator makes at the same moment is never overwritten. They
    // also do not increase the version, so a user logging in does not make an administrator's save fail.

    /**
     * A successful login: stores the time and clears the failed-attempt counter and any lock. Returns 0 when the
     * account was retired meanwhile (the login must then fail like one to an unknown account).
     */
    @Transactional
    @Modifying
    @Query("update Users u set u.lastLoginAt = :at, u.failedLoginAttempts = 0, u.lockedUntil = null"
            + " where u.id = :id and u.deletedAt is null")
    int recordSuccessfulLogin(@Param("id") String id, @Param("at") Instant at);

    /**
     * Counts one login attempt as a failure BEFORE its password is checked. When the counter reaches
     * {@code maxFailures}, the account is locked until {@code until}. Returns 1 when the attempt was counted and
     * 0 when nothing changed: the account is locked at {@code now}, retired or gone.
     *
     * <p>It is one single UPDATE, so the database runs it for one login at a time: once the attempt that reaches
     * the limit is stored, every other login finds the lock and gets 0. That is why at most {@code maxFailures}
     * passwords are checked before the account is locked, however many logins arrive together.
     *
     * <p>{@code lockedUntil} must be assigned FIRST. MySQL works through the SET list from left to right and
     * later expressions see the values already assigned, so the CASE has to read the counter before it is
     * increased.
     */
    @Transactional
    @Modifying
    @Query("update Users u set"
            + " u.lockedUntil = case when coalesce(u.failedLoginAttempts, 0) + 1 >= :maxFailures then :until"
            + " else u.lockedUntil end,"
            + " u.failedLoginAttempts = coalesce(u.failedLoginAttempts, 0) + 1"
            + " where u.id = :id and u.deletedAt is null and (u.lockedUntil is null or u.lockedUntil <= :now)")
    int reserveLoginAttempt(@Param("id") String id, @Param("now") Instant now,
            @Param("maxFailures") int maxFailures, @Param("until") Instant until);

    /** The current lock end of an account (empty when it is not locked or does not exist). */
    @Query("select u.lockedUntil from Users u where u.id = :id")
    Optional<Instant> findLockedUntil(@Param("id") String id);

    /**
     * Replaces an old plain-text password with its BCrypt hash, but only while the row still holds that
     * plain-text value: a password changed in the meantime is never overwritten.
     */
    @Transactional
    @Modifying
    @Query("update Users u set u.password = :hash where u.id = :id and u.password = :oldStored")
    int upgradeLegacyPassword(@Param("id") String id, @Param("oldStored") String oldStored,
            @Param("hash") String hash);

    /** Sets role and type of a row from before roles existed (role still null). */
    @Transactional
    @Modifying
    @Query("update Users u set u.role = :role, u.type = :type where u.id = :id and u.role is null")
    int backfillRole(@Param("id") String id, @Param("role") Role role, @Param("type") String type);
}
