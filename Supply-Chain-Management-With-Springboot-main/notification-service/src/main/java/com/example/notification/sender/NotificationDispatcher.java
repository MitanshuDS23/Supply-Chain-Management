package com.example.notification.sender;

import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Sends EMAIL and SMS notifications through the matching {@link NotificationSender}.
 * Inside a database transaction the sending waits for the commit, so nothing is sent for a notification that
 * was rolled back. If a sender fails, the error is only logged; the notification stays stored.
 */
@Component
@Slf4j
public class NotificationDispatcher {

    private final Map<NotificationChannel, NotificationSender> senders = new EnumMap<>(NotificationChannel.class);

    /** {@code senders} arrive in @Order order; the first one registered for a channel wins. */
    public NotificationDispatcher(List<NotificationSender> senders) {
        for (NotificationSender sender : senders) {
            this.senders.putIfAbsent(sender.channel(), sender);
        }
        log.info("Notification senders: {}", this.senders);
    }

    public void dispatch(List<Notification> notifications) {
        // In-app notifications are only stored; nothing has to be sent for them.
        List<OutboundMessage> messages = new ArrayList<>();
        for (Notification notification : notifications) {
            if (notification.getChannel() != NotificationChannel.IN_APP) {
                messages.add(OutboundMessage.of(notification));
            }
        }
        if (messages.isEmpty()) {
            return;
        }
        boolean insideTransaction = TransactionSynchronizationManager.isSynchronizationActive();
        if (!insideTransaction) {
            sendAll(messages);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sendAll(messages);
            }
        });
    }

    private void sendAll(List<OutboundMessage> messages) {
        for (OutboundMessage message : messages) {
            send(message);
        }
    }

    private void send(OutboundMessage message) {
        NotificationSender sender = senders.get(message.channel());
        if (sender == null) {
            log.warn("No sender for channel {}; notification {} not delivered", message.channel(),
                    message.notificationId());
            return;
        }
        try {
            sender.send(message);
        } catch (RuntimeException e) {
            log.error("Delivering notification {} via {} to {} failed: {}", message.notificationId(),
                    message.channel(), message.recipient(), e.getMessage(), e);
        }
    }
}
