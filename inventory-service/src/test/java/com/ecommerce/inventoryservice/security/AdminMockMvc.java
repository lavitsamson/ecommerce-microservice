package com.ecommerce.inventoryservice.security;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * MockMvc requests act as an admin by default (a request's own Authorization header wins). Access
 * control itself is tested in {@link JwtAuthenticationFilterTest}.
 */
@TestConfiguration
public class AdminMockMvc {

    @Bean
    MockMvcBuilderCustomizer adminTokenByDefault() {
        return builder -> builder.defaultRequest(get("/").header(HttpHeaders.AUTHORIZATION, TestTokens.adminBearer()));
    }
}
