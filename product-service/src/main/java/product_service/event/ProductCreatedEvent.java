package product_service.event;

/** Published on {@code product-events}; inventory-service creates the stock row from it. */
public record ProductCreatedEvent(String skuCode, int quantity) {
}
