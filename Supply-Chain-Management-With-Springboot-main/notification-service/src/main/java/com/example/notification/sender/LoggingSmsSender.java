package com.example.notification.sender;

import com.example.notification.domain.NotificationChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Default SMS sender: writes the text message to the log. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class LoggingSmsSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingSmsSender.class);

    @Override
    public NotificationChannel channel() {
        return NotificationChannel.SMS;
    }

    @Override
    public void send(OutboundMessage message) {
        log.info("[SMS] notification={} to={} severity={} text=\"{}: {}\"", message.notificationId(),
                message.recipient(), message.severity(), message.subject(), message.body());
    }
}
