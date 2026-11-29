package com.example.notification.service;

import com.example.common.security.AuthUser;
import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationChannel;
import com.example.notification.domain.NotificationRead;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import com.example.notification.domain.ProcessedEvent;
import com.example.notification.dto.CreateNotificationRequest;
import com.example.notification.dto.NotificationResponse;
import com.example.notification.mapping.NotificationDraft;
import com.example.notification.mapping.Recipients;
import com.example.notification.repository.NotificationReadRepository;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.ProcessedEventRepository;
import com.example.notification.sender.NotificationDispatcher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Business logic for notifications: creating them from events, the personal inbox and administration. */
@Service
@Slf4j
@RequiredArgsConstructor
public class NotificationService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
    private static final Set<String> KNOWN_ROLES = Set.of(Roles.ADMIN, Roles.MANAGER, Roles.PROCUREMENT_OFFICER,
            Roles.WAREHOUSE_STAFF, Roles.DELIVERY_AGENT, Roles.FINANCE, Roles.SUPPLIER, Roles.CUSTOMER, Roles.SERVICE);

    private final NotificationRepository notificationRepository;
    private final NotificationReadRepository readRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final NotificationDispatcher dispatcher;
    private final Clock clock;

    // ---------------------------------------------------------------- from events

    /**
     * Stores the notifications of one Kafka event. Each event is stored only once: its key is saved in the
     * same transaction, and an event whose key already exists is skipped. A CRITICAL notification also gets
     * an EMAIL copy, which is sent after the commit.
     *
     * @return number of notifications created (0 when the event was already processed)
     */
    @Transactional
    public int createFromEvent(String eventKey, String topic, List<NotificationDraft> drafts) {
        if (processedEventRepository.existsById(eventKey)) {
            log.debug("Event {} from {} already processed", eventKey, topic);
            return 0;
        }
        LocalDateTime now = now();
        // Saved and flushed first: if the same event arrives twice at once, the second one fails here
        // (same primary key) before it writes any notification.
        processedEventRepository.saveAndFlush(new ProcessedEvent(eventKey, topic, now));

        List<Notification> notifications = new ArrayList<>();
        for (NotificationDraft draft : drafts) {
            Notification notification = Notification.create(draft.recipient(), NotificationChannel.IN_APP,
                    draft.type(), draft.severity(), draft.title(), draft.message(), draft.referenceType(),
                    draft.referenceId(), now);
            notifications.add(notification);
            if (draft.severity() == NotificationSeverity.CRITICAL) {
                notifications.add(notification.emailDeliveryCopy());
            }
        }
        List<Notification> saved = notificationRepository.saveAll(notifications);
        dispatcher.dispatch(saved);
        log.info("Created {} notification(s) from {} event", saved.size(), topic);
        return saved.size();
    }

    // ---------------------------------------------------------------- personal inbox

    /**
     * The caller's inbox, newest first: notifications addressed to the caller's username, party id or one of
     * the caller's roles ("ROLE:..."), each with the caller's own read state. The automatic EMAIL copies of
     * CRITICAL alerts are left out, so an alert is listed once.
     */
    @Transactional(readOnly = true)
    public Page<NotificationResponse> listMine(boolean unreadOnly, int page, int size) {
        Pageable pageable = Paging.of(page, size, NEWEST_FIRST);
        AuthUser user = currentUser();
        List<String> recipients = recipientsOf(user);
        if (unreadOnly) {
            return notificationRepository.findUnreadFor(recipients, user.username(), pageable)
                    .map(notification -> NotificationResponse.forReader(notification, null));
        }
        Page<Notification> result = notificationRepository.findByRecipientInAndDeliveryCopyFalse(recipients, pageable);
        Map<Long, LocalDateTime> readTimes = readTimesOf(user.username(), result.getContent());
        return result.map(notification -> NotificationResponse.forReader(notification,
                readTimes.get(notification.getId())));
    }

    /** When the user read each of the given notifications (notification id -> read time). */
    private Map<Long, LocalDateTime> readTimesOf(String username, List<Notification> notifications) {
        List<Long> ids = new ArrayList<>();
        for (Notification notification : notifications) {
            ids.add(notification.getId());
        }
        Map<Long, LocalDateTime> readTimes = new HashMap<>();
        if (ids.isEmpty()) {
            return readTimes;
        }
        for (NotificationRead read : readRepository.findByUsernameAndNotificationIdIn(username, ids)) {
            readTimes.putIfAbsent(read.getNotificationId(), read.getReadAt());
        }
        return readTimes;
    }

    @Transactional(readOnly = true)
    public long unreadCount() {
        AuthUser user = currentUser();
        return notificationRepository.countUnreadFor(recipientsOf(user), user.username());
    }

    @Transactional(readOnly = true)
    public boolean isProcessed(String eventKey) {
        return processedEventRepository.existsById(eventKey);
    }

    /**
     * Marks the notification as read for the caller only. Calling it twice (double click, retry) is fine: the
     * read record is written with INSERT IGNORE and then read back, so every call answers 200 with the first
     * read time. 404 unless the notification is addressed to the caller, the caller's party id or one of the
     * caller's roles.
     */
    @Transactional
    public NotificationResponse markRead(Long id) {
        AuthUser user = currentUser();
        Notification notification = notificationRepository.findByIdAndRecipientIn(id, recipientsOf(user))
                .orElseThrow(() -> new ResourceNotFoundException("Notification " + id + " not found"));
        LocalDateTime now = now();
        readRepository.insertIgnore(id, user.username(), now);

        Optional<NotificationRead> receipt = readRepository.findReceiptForShare(id, user.username());
        LocalDateTime readAt = receipt.isPresent() ? receipt.get().getReadAt() : null;
        if (readAt == null) {
            log.warn("Read receipt of notification {} for {} not found after insert", id, user.username());
            readAt = now;
        }
        // A notification addressed directly to this user also gets its own "read" flag (shown in the admin view).
        if (user.username().equalsIgnoreCase(notification.getRecipient())) {
            notification.markRead(readAt);
        }
        return NotificationResponse.forReader(notification, readAt);
    }

    /** Marks everything in the caller's inbox read for the caller; returns how many became read. */
    @Transactional
    public int markAllRead() {
        AuthUser user = currentUser();
        LocalDateTime now = now();
        int marked = readRepository.markAllRead(recipientsOf(user), user.username(), now);
        notificationRepository.markAllRead(List.of(user.username()), now);
        return marked;
    }

    // ---------------------------------------------------------------- administration

    @Transactional(readOnly = true)
    public Page<NotificationResponse> listAll(NotificationType type, NotificationSeverity severity, int page,
            int size) {
        return notificationRepository.search(type, severity, Paging.of(page, size, NEWEST_FIRST))
                .map(NotificationResponse::from);
    }

    /** Creates a notification by hand. Channel, severity and type have defaults when the request leaves them out. */
    @Transactional
    public NotificationResponse create(CreateNotificationRequest request) {
        String recipient = request.recipient().trim();
        if (Recipients.isRoleRecipient(recipient)
                && !KNOWN_ROLES.contains(recipient.substring(Recipients.ROLE_PREFIX.length()))) {
            throw new BadRequestException("Unknown role recipient '" + recipient + "'; expected ROLE:<one of "
                    + KNOWN_ROLES + ">");
        }
        NotificationChannel channel = request.channel() != null ? request.channel() : NotificationChannel.IN_APP;
        NotificationSeverity severity = request.severity() != null ? request.severity() : NotificationSeverity.INFO;
        NotificationType type = request.type() != null ? request.type() : NotificationType.SYSTEM;

        Notification notification = Notification.create(recipient, channel, type, severity, request.title().trim(),
                request.message().trim(), clean(request.referenceType()), clean(request.referenceId()), now());
        List<Notification> toSave = new ArrayList<>();
        toSave.add(notification);
        if (severity == NotificationSeverity.CRITICAL && channel != NotificationChannel.EMAIL) {
            toSave.add(notification.emailDeliveryCopy());
        }
        List<Notification> saved = notificationRepository.saveAll(toSave);
        dispatcher.dispatch(saved);
        log.info("Notification {} ({}) for {} created by {}", notification.getId(), channel, recipient,
                SecurityUtils.currentUsername());
        return NotificationResponse.from(saved.get(0));
    }

    @Transactional
    public void delete(Long id) {
        Notification notification = notificationRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Notification " + id + " not found"));
        readRepository.deleteByNotificationId(id);
        notificationRepository.delete(notification);
        log.info("Notification {} deleted by {}", id, SecurityUtils.currentUsername());
    }

    // ---------------------------------------------------------------- helpers

    private static AuthUser currentUser() {
        return SecurityUtils.currentUser().orElseThrow(() -> new ForbiddenException("No authenticated user"));
    }

    /** Everything the user can be addressed by: username, party id and "ROLE:" + each role. */
    private static List<String> recipientsOf(AuthUser user) {
        return Recipients.visibleTo(user);
    }

    /** The current time, cut to microseconds. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
