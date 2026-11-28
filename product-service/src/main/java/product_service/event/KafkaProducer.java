package product_service.event;

import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends domain events to Kafka only after the database transaction that produced them has committed,
 * so other services never hear about a change that was rolled back.
 * <p>
 * Created and deleted events share one topic keyed by SKU, so consumers see them for a given SKU
 * in the order they happened.
 * <p>
 * Limitation: if Kafka is unreachable right after the commit, the event is lost (no transactional outbox yet).
 */
@Component
public class KafkaProducer {

    public static final String PRODUCT_EVENTS_TOPIC = "product-events";

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public KafkaProducer(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @TransactionalEventListener
    public void on(ProductCreatedEvent event) {
        kafkaTemplate.send(PRODUCT_EVENTS_TOPIC, event.skuCode(), event);
    }

    @TransactionalEventListener
    public void on(ProductDeletedEvent event) {
        kafkaTemplate.send(PRODUCT_EVENTS_TOPIC, event.skuCode(), event);
    }
}
