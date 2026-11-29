package com.example.notification.service;

import com.example.common.security.AuthUser;
import com.example.common.web.BadRequestException;
import com.example.common.web.ResourceNotFoundException;
import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationChannel;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import com.example.notification.domain.ProcessedEvent;
import com.example.notification.dto.CreateNotificationRequest;
import com.example.notification.dto.NotificationResponse;
import com.example.notification.mapping.NotificationDraft;
import com.example.notification.repository.NotificationRepository;
import com.example.notification.repository.NotificationReadRepository;
import com.example.notification.domain.NotificationRead;
import com.example.notification.repository.ProcessedEventRepository;
import com.example.notification.sender.NotificationDispatcher;
import com.example.notification.sender.NotificationSender;
import com.example.notification.sender.OutboundMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC);

    @Mock
    private NotificationRepository notificationRepository;
    @Mock
    private ProcessedEventRepository processedEventRepository;
    @Mock
    private NotificationReadRepository readRepository;

    private final List<OutboundMessage> emails = new ArrayList<>();
    private NotificationService service;

    @BeforeEach
    void setUp() {
        NotificationSender recordingEmail = new NotificationSender() {
            @Override
            public NotificationChannel channel() {
                return NotificationChannel.EMAIL;
            }

            @Override
            public void send(OutboundMessage message) {
                emails.add(message);
            }
        };
        service = new NotificationService(notificationRepository, readRepository, processedEventRepository,
                new NotificationDispatcher(List.of(recordingEmail)), CLOCK);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static void login(String username, String... roles) {
        login(new AuthUser(username, null, List.of(roles)));
    }

    /** A SUPPLIER account linked to supplier record {@code supplierId} (JWT claim "supplierId"). */
    private static void loginSupplier(String username, String supplierId) {
        login(new AuthUser(username, null, List.of("SUPPLIER"), supplierId));
    }

    private static void login(AuthUser user) {
        var authorities = user.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "token", authorities));
    }

    @SuppressWarnings("unchecked")
    private List<String> inboxRecipients() {
        ArgumentCaptor<Collection<String>> recipients = ArgumentCaptor.forClass(Collection.class);
        verify(notificationRepository).findByRecipientInAndDeliveryCopyFalse(recipients.capture(),
                any(Pageable.class));
        return List.copyOf(recipients.getValue());
    }

    @SuppressWarnings("unchecked")
    private void saveAllAssignsIds() {
        AtomicLong ids = new AtomicLong(1);
        when(notificationRepository.saveAll(anyList())).thenAnswer(inv -> {
            List<Notification> list = inv.getArgument(0);
            list.forEach(n -> n.setId(ids.getAndIncrement()));
            return list;
        });
    }

    private static NotificationDraft draft(String recipient, NotificationSeverity severity) {
        return new NotificationDraft(recipient, NotificationType.LOW_STOCK, severity, "Out of stock: Milk", "msg",
                "PRODUCT", "1");
    }

    private static Notification notification(long id, String recipient) {
        Notification n = Notification.create(recipient, NotificationChannel.IN_APP, NotificationType.ORDER,
                NotificationSeverity.INFO, "t", "m", "ORDER", "7", LocalDateTime.now(CLOCK));
        n.setId(id);
        return n;
    }

    // ------------------------------------------------------------ event handling

    @Test
    @SuppressWarnings("unchecked")
    void criticalEventCreatesInAppNotificationsPlusDispatchedEmailCopies() {
        when(processedEventRepository.existsById("k1")).thenReturn(false);
        saveAllAssignsIds();

        int created = service.createFromEvent("k1", "inventory-events",
                List.of(draft("ROLE:MANAGER", NotificationSeverity.CRITICAL),
                        draft("ROLE:PROCUREMENT_OFFICER", NotificationSeverity.CRITICAL)));

        assertThat(created).isEqualTo(4);
        ArgumentCaptor<List<Notification>> saved = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).extracting(Notification::getChannel).containsExactly(
                NotificationChannel.IN_APP, NotificationChannel.EMAIL, NotificationChannel.IN_APP,
                NotificationChannel.EMAIL);
        // the EMAIL copies are delivery records, kept out of the inbox
        assertThat(saved.getValue()).extracting(Notification::isDeliveryCopy).containsExactly(false, true, false, true);
        assertThat(saved.getValue()).allSatisfy(n -> {
            assertThat(n.isRead()).isFalse();
            assertThat(n.getReferenceType()).isEqualTo("PRODUCT");
            assertThat(n.getReferenceId()).isEqualTo("1");
        });
        assertThat(emails).extracting(OutboundMessage::recipient)
                .containsExactly("ROLE:MANAGER", "ROLE:PROCUREMENT_OFFICER");
        verify(processedEventRepository).saveAndFlush(any(ProcessedEvent.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonCriticalEventCreatesOnlyInAppNotifications() {
        when(processedEventRepository.existsById("k2")).thenReturn(false);
        saveAllAssignsIds();
        service.createFromEvent("k2", "order-events", List.of(draft("customer", NotificationSeverity.INFO)));
        ArgumentCaptor<List<Notification>> saved = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(saved.capture());
        assertThat(saved.getValue()).singleElement()
                .satisfies(n -> assertThat(n.getChannel()).isEqualTo(NotificationChannel.IN_APP));
        assertThat(emails).isEmpty();
    }

    @Test
    void alreadyProcessedEventIsSkipped() {
        when(processedEventRepository.existsById("k1")).thenReturn(true);
        assertThat(service.createFromEvent("k1", "inventory-events",
                List.of(draft("ROLE:MANAGER", NotificationSeverity.CRITICAL)))).isZero();
        verify(notificationRepository, never()).saveAll(anyList());
        verify(processedEventRepository, never()).saveAndFlush(any());
        assertThat(emails).isEmpty();
    }

    // ------------------------------------------------------------ visibility

    @Test
    @SuppressWarnings("unchecked")
    void inboxQueriesUsernameAndEveryRoleRecipient() {
        login("manager", "MANAGER", "FINANCE");
        when(notificationRepository.findByRecipientInAndDeliveryCopyFalse(anyList(), any(Pageable.class)))
                .thenReturn(Page.empty());
        service.listMine(false, 0, 20);
        ArgumentCaptor<Collection<String>> recipients = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(notificationRepository).findByRecipientInAndDeliveryCopyFalse(recipients.capture(),
                pageable.capture());
        assertThat(recipients.getValue()).containsExactly("manager", "ROLE:MANAGER", "ROLE:FINANCE");
        assertThat(pageable.getValue().getSort().getOrderFor("createdAt").isDescending()).isTrue();
    }

    @Test
    void unreadOnlyAndUnreadCountArePerReader() {
        login("customer", "CUSTOMER");
        when(notificationRepository.findUnreadFor(eq(List.of("customer", "ROLE:CUSTOMER")), eq("customer"),
                any(Pageable.class))).thenReturn(Page.empty());
        when(notificationRepository.countUnreadFor(List.of("customer", "ROLE:CUSTOMER"), "customer")).thenReturn(3L);
        service.listMine(true, 0, 20);
        assertThat(service.unreadCount()).isEqualTo(3L);
    }

    @Test
    void linkedSupplierAlsoSeesNotificationsAddressedToItsSupplierRecord() {
        loginSupplier("acme-login", "SUP-1001");
        when(notificationRepository.findByRecipientInAndDeliveryCopyFalse(anyList(), any(Pageable.class)))
                .thenReturn(Page.empty());
        service.listMine(false, 0, 20);
        assertThat(inboxRecipients()).containsExactly("acme-login", "SUP-1001", "ROLE:SUPPLIER");
    }

    @Test
    void unlinkedSupplierSeesNoPartyNotifications() {
        login("SUP-1003", "SUPPLIER"); // self-registered, no supplierId claim
        when(notificationRepository.findByRecipientInAndDeliveryCopyFalse(anyList(), any(Pageable.class)))
                .thenReturn(Page.empty());
        when(notificationRepository.countUnreadFor(List.of("SUP-1003", "ROLE:SUPPLIER"), "SUP-1003"))
                .thenReturn(0L);
        when(readRepository.markAllRead(List.of("SUP-1003", "ROLE:SUPPLIER"), "SUP-1003",
                LocalDateTime.now(CLOCK))).thenReturn(0);

        service.listMine(false, 0, 20);
        assertThat(service.unreadCount()).isZero();
        assertThat(service.markAllRead()).isZero();

        // the placeholder party id of an unlinked account is never queried as a recipient
        assertThat(inboxRecipients()).containsExactly("SUP-1003", "ROLE:SUPPLIER")
                .doesNotContain(AuthUser.UNLINKED_SUPPLIER);
    }

    @Test
    void unlinkedSupplierCannotMarkAPartyNotificationRead() {
        login("supplier", "SUPPLIER");
        when(notificationRepository.findByIdAndRecipientIn(eq(9L), eq(List.of("supplier", "ROLE:SUPPLIER"))))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.markRead(9L)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(readRepository);
    }

    @Test
    void inboxAndAdminListRejectPagesWhoseOffsetOverflows() {
        login("manager", "MANAGER");
        assertThatThrownBy(() -> service.listMine(false, Integer.MAX_VALUE, 2))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.listMine(true, -1, 20)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.listAll(null, null, 1_073_741_824, 2))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(notificationRepository);
    }

    @Test
    void inboxShowsTheCallersOwnReadState() {
        login("manager", "MANAGER");
        Notification readByMe = notification(1, "ROLE:MANAGER");
        Notification unreadByMe = notification(2, "ROLE:MANAGER");
        when(notificationRepository.findByRecipientInAndDeliveryCopyFalse(anyList(), any(Pageable.class)))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(readByMe, unreadByMe)));
        LocalDateTime at = LocalDateTime.now(CLOCK).minusHours(1);
        when(readRepository.findByUsernameAndNotificationIdIn("manager", List.of(1L, 2L)))
                .thenReturn(List.of(new NotificationRead(1L, "manager", at)));

        List<NotificationResponse> inbox = service.listMine(false, 0, 20).getContent();

        assertThat(inbox.get(0).read()).isTrue();
        assertThat(inbox.get(0).readAt()).isEqualTo(at);
        assertThat(inbox.get(1).read()).isFalse();
    }

    @Test
    void markReadOfNotificationAddressedToSomeoneElseIs404() {
        login("customer", "CUSTOMER");
        when(notificationRepository.findByIdAndRecipientIn(eq(9L), eq(List.of("customer", "ROLE:CUSTOMER"))))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.markRead(9L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void markReadOfRoleNotificationIsRecordedForTheReaderOnly() {
        login("finance", "FINANCE");
        Notification n = notification(3, "ROLE:FINANCE");
        LocalDateTime now = LocalDateTime.now(CLOCK);
        when(notificationRepository.findByIdAndRecipientIn(eq(3L), eq(List.of("finance", "ROLE:FINANCE"))))
                .thenReturn(Optional.of(n));
        when(readRepository.insertIgnore(3L, "finance", now)).thenReturn(1);
        when(readRepository.findReceiptForShare(3L, "finance"))
                .thenReturn(Optional.of(new NotificationRead(3L, "finance", now)));

        NotificationResponse r = service.markRead(3L);

        assertThat(r.read()).isTrue();
        assertThat(r.readAt()).isEqualTo(now);
        verify(readRepository).insertIgnore(3L, "finance", now);
        verify(readRepository, never()).save(any());
        // the shared row is untouched, so every other FINANCE user still sees it as unread
        assertThat(n.isRead()).isFalse();
    }

    @Test
    void markReadIsIdempotentAndKeepsTheFirstReadTime() {
        login("finance", "FINANCE");
        Notification n = notification(3, "ROLE:FINANCE");
        LocalDateTime first = LocalDateTime.now(CLOCK).minusDays(1);
        when(notificationRepository.findByIdAndRecipientIn(eq(3L), anyList())).thenReturn(Optional.of(n));
        when(readRepository.insertIgnore(3L, "finance", LocalDateTime.now(CLOCK))).thenReturn(0); // already read
        when(readRepository.findReceiptForShare(3L, "finance"))
                .thenReturn(Optional.of(new NotificationRead(3L, "finance", first)));

        assertThat(service.markRead(3L).readAt()).isEqualTo(first);
        verify(readRepository, never()).save(any());
    }

    @Test
    void concurrentDuplicateMarkReadAnswersWithTheOriginalReadTime() {
        // two requests for the same receipt: the other one inserted it first, so this INSERT IGNORE stores
        // nothing (no unique-key violation, no 409) and the locking re-read returns the winner's receipt
        login("customer", "CUSTOMER");
        Notification n = notification(4, "customer");
        LocalDateTime winner = LocalDateTime.now(CLOCK).minusNanos(3_000);
        when(notificationRepository.findByIdAndRecipientIn(eq(4L), anyList())).thenReturn(Optional.of(n));
        when(readRepository.insertIgnore(4L, "customer", LocalDateTime.now(CLOCK))).thenReturn(0);
        when(readRepository.findReceiptForShare(4L, "customer"))
                .thenReturn(Optional.of(new NotificationRead(4L, "customer", winner)));

        NotificationResponse r = service.markRead(4L);

        assertThat(r.read()).isTrue();
        assertThat(r.readAt()).isEqualTo(winner);
        // the row flag of a directly addressed notification carries the same first read time
        assertThat(n.isRead()).isTrue();
        assertThat(n.getReadAt()).isEqualTo(winner);
    }

    @Test
    void markReadOfDirectNotificationAlsoSetsTheRowFlag() {
        login("customer", "CUSTOMER");
        Notification n = notification(4, "customer");
        LocalDateTime now = LocalDateTime.now(CLOCK);
        when(notificationRepository.findByIdAndRecipientIn(eq(4L), anyList())).thenReturn(Optional.of(n));
        when(readRepository.insertIgnore(4L, "customer", now)).thenReturn(1);
        when(readRepository.findReceiptForShare(4L, "customer"))
                .thenReturn(Optional.of(new NotificationRead(4L, "customer", now)));

        service.markRead(4L);

        assertThat(n.isRead()).isTrue();
        assertThat(n.getReadAt()).isEqualTo(now);
    }

    @Test
    void readAllIsScopedToCallerRecipientsAndRecordedPerReader() {
        login("delivery", "DELIVERY_AGENT");
        when(readRepository.markAllRead(eq(List.of("delivery", "ROLE:DELIVERY_AGENT")), eq("delivery"), any()))
                .thenReturn(2);
        assertThat(service.markAllRead()).isEqualTo(2);
        // only the caller's directly addressed rows get the row-level flag
        verify(notificationRepository).markAllRead(eq(List.of("delivery")), any());
    }

    // ------------------------------------------------------------ admin create

    @Test
    void manualCriticalNotificationAlsoSendsEmail() {
        login("manager", "MANAGER");
        saveAllAssignsIds();
        NotificationResponse r = service.create(new CreateNotificationRequest("ROLE:WAREHOUSE_STAFF", null, null,
                NotificationSeverity.CRITICAL, "Fire drill", "Evacuate at 3pm", null, null));
        assertThat(r.channel()).isEqualTo(NotificationChannel.IN_APP);
        assertThat(r.type()).isEqualTo(NotificationType.SYSTEM);
        assertThat(emails).singleElement().satisfies(m -> assertThat(m.subject()).isEqualTo("Fire drill"));
    }

    @Test
    void manualEmailNotificationIsAddressedNotACopy() {
        login("manager", "MANAGER");
        saveAllAssignsIds();
        NotificationResponse r = service.create(new CreateNotificationRequest("customer", NotificationChannel.EMAIL,
                NotificationType.ORDER, NotificationSeverity.CRITICAL, "Order issue", "Call us", "ORDER", "7"));
        assertThat(r.channel()).isEqualTo(NotificationChannel.EMAIL);
        ArgumentCaptor<List<Notification>> saved = captureSaved();
        assertThat(saved.getValue()).singleElement().satisfies(n -> assertThat(n.isDeliveryCopy()).isFalse());
        assertThat(emails).singleElement().satisfies(m -> assertThat(m.recipient()).isEqualTo("customer"));
    }

    @Test
    void longEventTextIsTruncatedToColumnSizes() {
        Notification n = Notification.create("customer", NotificationChannel.IN_APP, NotificationType.PRODUCT,
                NotificationSeverity.INFO, "t".repeat(500), "m".repeat(5000), "r".repeat(80), "9".repeat(300),
                LocalDateTime.now(CLOCK));
        assertThat(n.getTitle()).hasSize(Notification.MAX_TITLE);
        assertThat(n.getMessage()).hasSize(Notification.MAX_MESSAGE).endsWith("\u2026");
        assertThat(n.getReferenceType()).hasSize(Notification.MAX_REFERENCE_TYPE);
        assertThat(n.getReferenceId()).hasSize(Notification.MAX_REFERENCE_ID);
    }

    @SuppressWarnings("unchecked")
    private ArgumentCaptor<List<Notification>> captureSaved() {
        ArgumentCaptor<List<Notification>> saved = ArgumentCaptor.forClass(List.class);
        verify(notificationRepository).saveAll(saved.capture());
        return saved;
    }

    @Test
    void manualNotificationToUnknownRoleIsRejected() {
        login("manager", "MANAGER");
        assertThatThrownBy(() -> service.create(new CreateNotificationRequest("ROLE:WIZARD", null, null, null, "t",
                "m", null, null))).isInstanceOf(BadRequestException.class);
        verify(notificationRepository, never()).saveAll(anyList());
    }

    @Test
    void deleteMissingIs404() {
        when(notificationRepository.findById(5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.delete(5L)).isInstanceOf(ResourceNotFoundException.class);
    }
}
