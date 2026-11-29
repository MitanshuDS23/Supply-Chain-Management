package com.example.notification.sender;

import com.example.notification.domain.NotificationChannel;

/**
 * Delivers notifications through an external channel (EMAIL, SMS). The default implementations only
 * log; register another bean for the same channel with a higher precedence {@code @Order} to replace them.
 * A "ROLE:&lt;ROLE&gt;" recipient is expected to be expanded to the role members by a real implementation.
 */
public interface NotificationSender {

    NotificationChannel channel();

    void send(OutboundMessage message);
}
