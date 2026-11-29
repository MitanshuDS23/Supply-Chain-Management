package com.example.notification.sender;

import com.example.notification.domain.NotificationChannel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** Default EMAIL sender: writes the e-mail to the log. */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class LoggingEmailSender implements NotificationSender {

    private static final Logger log = LoggerFactory.getLogger(LoggingEmailSender.class);

    @Override
    public NotificationChannel channel() {
        return NotificationChannel.EMAIL;
    }

    @Override
    public void send(OutboundMessage message) {
        log.info("[EMAIL] notification={} to={} severity={} subject=\"{}\" body=\"{}\"", message.notificationId(),
                message.recipient(), message.severity(), message.subject(), message.body());
    }
}
