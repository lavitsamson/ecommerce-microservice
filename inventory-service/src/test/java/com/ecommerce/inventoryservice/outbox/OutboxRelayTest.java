package com.ecommerce.inventoryservice.outbox;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    @Mock
    private OutboxRepository repository;
    @Mock
    private KafkaTemplate<String, String> kafkaTemplate;
    @Mock
    private PlatformTransactionManager transactionManager;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        StaticListableBeanFactory noTracing = new StaticListableBeanFactory(); // tracing off: no-op spans
        relay = new OutboxRelay(repository, kafkaTemplate, transactionManager,
                noTracing.getBeanProvider(Tracer.class), noTracing.getBeanProvider(Propagator.class), meters);
    }

    private static OutboxEvent event(long id) {
        return OutboxEvent.builder().id(id).topic("topic").key("key-" + id).eventType("type" + id)
                .payload("{\"n\":" + id + "}").createdAt(Instant.now()).build();
    }

    @SuppressWarnings("unchecked")
    private void kafkaAccepts() {
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsEachMessageWithItsKeyAndTypeIdThenDeletesIt() {
        OutboxEvent first = event(1);
        OutboxEvent second = event(2);
        when(repository.findTop100ByOrderByIdAsc()).thenReturn(List.of(first, second));
        kafkaAccepts();

        relay.relay();

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        InOrder order = inOrder(kafkaTemplate, repository);
        order.verify(kafkaTemplate).send(sent.capture());
        order.verify(repository).delete(first);
        order.verify(kafkaTemplate).send(sent.capture());
        order.verify(repository).delete(second);

        ProducerRecord<String, String> record = sent.getAllValues().get(0);
        assertThat(record.topic()).isEqualTo("topic");
        assertThat(record.key()).isEqualTo("key-1");
        assertThat(record.value()).isEqualTo("{\"n\":1}");
        assertThat(new String(record.headers().lastHeader("__TypeId__").value(), StandardCharsets.UTF_8)).isEqualTo("type1");
    }

    @Test
    @SuppressWarnings("unchecked")
    void aFailedSendKeepsThatMessageAndEverythingAfterIt() {
        OutboxEvent first = event(1);
        OutboxEvent second = event(2);
        OutboxEvent third = event(3);
        when(repository.findTop100ByOrderByIdAsc()).thenReturn(List.of(first, second, third));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        relay.relay();

        verify(repository).delete(first);
        verify(repository, never()).delete(second);
        verify(repository, never()).delete(third);
        verify(kafkaTemplate, times(2)).send(any(ProducerRecord.class)); // the third was not tried
        verify(repository, times(1)).findTop100ByOrderByIdAsc(); // no retry loop within one run
        assertThat(meters.get("outbox.send.failures").counter().count()).isEqualTo(1);
    }

    @Test
    void aFullBatchIsFollowedByTheNextOne() {
        List<OutboxEvent> full = LongStream.rangeClosed(1, OutboxRelay.BATCH_SIZE).mapToObj(OutboxRelayTest::event).toList();
        when(repository.findTop100ByOrderByIdAsc()).thenReturn(full, List.of(event(101)), List.of());
        kafkaAccepts();

        relay.relay();

        verify(repository, times(2)).findTop100ByOrderByIdAsc();
        verify(repository, times(OutboxRelay.BATCH_SIZE + 1)).delete(any(OutboxEvent.class));
    }

    @Test
    void nothingToSend() {
        when(repository.findTop100ByOrderByIdAsc()).thenReturn(List.of());

        relay.relay();

        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    void pendingGaugeCountsTheOutbox() {
        when(repository.count()).thenReturn(7L);

        assertThat(meters.get("outbox.pending").gauge().value()).isEqualTo(7.0);
    }
}
