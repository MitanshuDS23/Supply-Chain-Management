package com.example.notification.repository;

import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /** Inbox: everything addressed to the recipients except automatic EMAIL delivery copies. */
    Page<Notification> findByRecipientInAndDeliveryCopyFalse(Collection<String> recipients, Pageable pageable);

    String UNREAD_FOR = " from Notification n where n.recipient in :recipients and n.deliveryCopy = false"
            + " and not exists (select r.id from NotificationRead r where r.notificationId = n.id"
            + " and r.username = :username)";

    /** Inbox items the given user has not read yet (read state is per user, see NotificationRead). */
    @Query(value = "select n" + UNREAD_FOR, countQuery = "select count(n)" + UNREAD_FOR)
    Page<Notification> findUnreadFor(@Param("recipients") Collection<String> recipients,
            @Param("username") String username, Pageable pageable);

    @Query("select count(n)" + UNREAD_FOR)
    long countUnreadFor(@Param("recipients") Collection<String> recipients, @Param("username") String username);

    Optional<Notification> findByIdAndRecipientIn(Long id, Collection<String> recipients);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Notification n set n.read = true, n.readAt = :now"
            + " where n.read = false and n.deliveryCopy = false and n.recipient in :recipients")
    int markAllRead(@Param("recipients") Collection<String> recipients, @Param("now") LocalDateTime now);

    @Query("select n from Notification n where (:type is null or n.type = :type)"
            + " and (:severity is null or n.severity = :severity)")
    Page<Notification> search(@Param("type") NotificationType type, @Param("severity") NotificationSeverity severity,
            Pageable pageable);
}
