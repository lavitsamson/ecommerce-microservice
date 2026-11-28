package product_service.dto;

import java.math.BigDecimal;

public record ProductPriceResponse(String skuCode, BigDecimal price) {
}
