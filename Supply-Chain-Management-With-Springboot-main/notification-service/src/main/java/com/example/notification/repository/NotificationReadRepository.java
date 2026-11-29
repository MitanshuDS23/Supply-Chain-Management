package com.example.notification.repository;

import com.example.notification.domain.NotificationRead;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface NotificationReadRepository extends JpaRepository<NotificationRead, Long> {

    /**
     * Records that {@code username} read the notification at {@code now}, unless a receipt exists already.
     * INSERT IGNORE (unique key uk_notification_read) makes a concurrent duplicate a no-op instead of a
     * constraint violation. Does not clear the persistence context.
     *
     * @return 1 if this call stored the receipt, 0 if one existed
     */
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "INSERT IGNORE INTO notification_reads (notification_id, username, read_at)"
            + " VALUES (:notificationId, :username, :now)")
    int insertIgnore(@Param("notificationId") Long notificationId, @Param("username") String username,
            @Param("now") LocalDateTime now);

    /**
     * The receipt, read with a shared lock (MySQL "FOR SHARE"). A locking read returns the latest committed row,
     * so it also finds a receipt that a concurrent request committed after this transaction's snapshot was taken
     * (a plain read under REPEATABLE READ would not). Shared locks do not conflict with each other.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select r from NotificationRead r where r.notificationId = :notificationId and r.username = :username")
    Optional<NotificationRead> findReceiptForShare(@Param("notificationId") Long notificationId,
            @Param("username") String username);

    List<NotificationRead> findByUsernameAndNotificationIdIn(String username, Collection<Long> notificationIds);

    /**
     * Marks every notification visible through {@code recipients} as read for {@code username} in one
     * statement. INSERT IGNORE keeps it idempotent under concurrent "read all" calls (unique key).
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = "INSERT IGNORE INTO notification_reads (notification_id, username, read_at)"
            + " SELECT n.id, :username, :now FROM notifications n"
            + " WHERE n.recipient IN (:recipients) AND n.delivery_copy = false"
            + " AND NOT EXISTS (SELECT 1 FROM notification_reads r WHERE r.notification_id = n.id"
            + " AND r.username = :username)")
    int markAllRead(@Param("recipients") Collection<String> recipients, @Param("username") String username,
            @Param("now") LocalDateTime now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from NotificationRead r where r.notificationId = :notificationId")
    int deleteByNotificationId(@Param("notificationId") Long notificationId);
}
