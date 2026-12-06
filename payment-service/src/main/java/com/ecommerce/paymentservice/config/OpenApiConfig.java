package com.ecommerce.paymentservice.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * The OpenAPI description at {@code /v3/api-docs}, shown with the other services' in the gateway's
 * Swagger UI ({@code http://localhost:8080/swagger-ui.html}).
 */
@Configuration
public class OpenApiConfig {

    static final String BEARER = "bearer";

    @Bean
    public OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Payment service")
                        .version("v1")
                        .description("""
                                Payments for orders. order-service asks for a payment once the stock is reserved; \
                                the payment provider is simulated (it declines amounts above a configured limit). \
                                A cancelled order's payment is refunded.

                                Called through the API gateway, which checks the JWT from `Authorization: Bearer <token>` \
                                (get one from `POST /api/users/login`). Errors are RFC 9457 problem details \
                                (`application/problem+json`).
                                """))
                // Relative: "Try it out" sends requests to wherever the docs were loaded from, the gateway.
                .servers(List.of(new Server().url("/").description("API gateway")))
                .components(new Components().addSecuritySchemes(BEARER, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList(BEARER));
    }

    /**
     * Hides the X-User-* headers: the gateway sets them from the verified token and drops any a
     * client sends, so they are not part of the public API.
     */
    @Bean
    public OperationCustomizer hideGatewayIdentityHeaders() {
        return (operation, handlerMethod) -> {
            if (operation.getParameters() != null) {
                operation.getParameters().removeIf(p -> "header".equals(p.getIn()) && p.getName().startsWith("X-User-"));
                if (operation.getParameters().isEmpty()) {
                    operation.setParameters(null);
                }
            }
            return operation;
        };
    }
}
