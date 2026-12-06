package com.ecommerce.notificationservice.service;

import com.ecommerce.notificationservice.event.OrderStatusChangedEvent;
import com.ecommerce.notificationservice.model.Notification;
import com.ecommerce.notificationservice.repository.NotificationRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock
    private NotificationRepository repository;
    @Mock
    private JavaMailSender mailSender;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(repository, mailSender, meters, "orders@shop.example");
    }

    private static OrderStatusChangedEvent event(String email, String status) {
        return new OrderStatusChangedEvent("o-1", "42", email, status, null, BigDecimal.TEN,
                List.of(new OrderStatusChangedEvent.Line("A", 1, BigDecimal.TEN)));
    }

    @Test
    void theRowIsWrittenBeforeTheEmailIsSent() {
        service.notify(event("a@example.com", "CONFIRMED"));

        InOrder order = inOrder(repository, mailSender);
        ArgumentCaptor<Notification> row = ArgumentCaptor.forClass(Notification.class);
        order.verify(repository).saveAndFlush(row.capture());
        ArgumentCaptor<SimpleMailMessage> mail = ArgumentCaptor.forClass(SimpleMailMessage.class);
        order.verify(mailSender).send(mail.capture());

        assertThat(row.getValue().getOrderStatus()).isEqualTo("CONFIRMED");
        assertThat(mail.getValue().getTo()).containsExactly("a@example.com");
        assertThat(mail.getValue().getFrom()).isEqualTo("orders@shop.example");
        assertThat(mail.getValue().getSubject()).isEqualTo("Your order o-1 is confirmed");
        assertThat(meters.get("notifications").tag("status", "CONFIRMED").counter().count()).isEqualTo(1);
    }

    @Test
    void aDuplicateIsNotSent() {
        when(repository.existsByOrderNumberAndOrderStatus("o-1", "CONFIRMED")).thenReturn(true);

        service.notify(event("a@example.com", "CONFIRMED"));

        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(mailSender);
    }

    @Test
    void noAddressNoEmail() {
        service.notify(event(" ", "CANCELLED"));

        verifyNoInteractions(mailSender);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void aFailedSendIsThrownSoTheMessageIsRetried() {
        doThrow(new MailSendException("down")).when(mailSender).send(any(SimpleMailMessage.class));

        assertThatThrownBy(() -> service.notify(event("a@example.com", "CONFIRMED"))).isInstanceOf(MailSendException.class);
        assertThat(meters.find("notifications").counter()).isNull();
    }
}
