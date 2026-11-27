package product_service.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Input for creating a product. Deliberately has no id, so a client cannot overwrite an existing product.
 */
public record ProductRequest(
        @NotBlank @Size(max = 255) String name,
        @Size(max = 2000) String description,
        @NotNull @DecimalMin(value = "0.0", inclusive = false) Double price,
        @NotNull @Min(0) Integer stock,
        @NotBlank @Size(max = 64) String skuCode
) {
}
