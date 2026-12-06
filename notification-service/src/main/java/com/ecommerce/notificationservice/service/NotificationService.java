package com.ecommerce.notificationservice.service;

import com.ecommerce.notificationservice.event.OrderStatusChangedEvent;
import com.ecommerce.notificationservice.model.Notification;
import com.ecommerce.notificationservice.repository.NotificationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.Instant;

/**
 * Emails the customer when an order is confirmed or cancelled.
 * <p>
 * One email per order and status: the notification row is written (and flushed, so a concurrent
 * duplicate fails on the unique key) before the email is sent, in one transaction. If sending fails,
 * the row is rolled back and Kafka retries the message (see KafkaConfig). A crash between sending
 * and the commit sends the email again on redelivery: at least once, like every consumer here.
 * <p>
 * Metric {@code notifications{status=CONFIRMED|CANCELLED}}.
 */
@Service
@Slf4j
public class NotificationService {

    private final NotificationRepository repository;
    private final JavaMailSender mailSender;
    private final MeterRegistry meters;
    private final String from;

    public NotificationService(NotificationRepository repository, JavaMailSender mailSender, MeterRegistry meters,
                               @Value("${notification.from}") String from) {
        this.repository = repository;
        this.mailSender = mailSender;
        this.meters = meters;
        this.from = from;
    }

    @Transactional
    public void notify(OrderStatusChangedEvent event) {
        String orderNumber = event.orderNumber();
        OrderEmail email = OrderEmail.of(event);
        if (email == null) {
            log.info("Order {} is {}: nothing to tell the customer", orderNumber, event.status());
            return;
        }
        if (!StringUtils.hasText(event.email())) {
            log.info("Order {} {}: no email address stored, nothing sent", orderNumber, event.status());
            return;
        }
        if (repository.existsByOrderNumberAndOrderStatus(orderNumber, event.status())) {
            log.info("Order {} {}: already emailed, ignoring the duplicate", orderNumber, event.status());
            return;
        }
        repository.saveAndFlush(Notification.builder()
                .orderNumber(orderNumber)
                .orderStatus(event.status())
                .subject(email.subject())
                .sentAt(Instant.now())
                .build());

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(event.email());
        message.setSubject(email.subject());
        message.setText(email.body());
        mailSender.send(message);

        meters.counter("notifications", "status", event.status()).increment();
        // The address stays out of the logs.
        log.info("Order {} {}: customer emailed", orderNumber, event.status());
    }
}
