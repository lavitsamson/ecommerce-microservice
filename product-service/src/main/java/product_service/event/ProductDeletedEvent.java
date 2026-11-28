package product_service.event;

/** Published on {@code product-events}; inventory-service removes the stock row. */
public record ProductDeletedEvent(String skuCode) {
}
