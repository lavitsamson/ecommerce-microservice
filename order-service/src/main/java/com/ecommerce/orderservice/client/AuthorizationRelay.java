package com.ecommerce.orderservice.client;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Calls to other services are made on behalf of the user: their token goes along, because every
 * service verifies it (inventory-service answers stock queries only for a logged-in user).
 * Feign calls run on the request thread (the circuit breaker has no thread pool), so the incoming
 * request is at hand.
 */
@Component
public class AuthorizationRelay implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        if (template.headers().containsKey(HttpHeaders.AUTHORIZATION)
                || !(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return;
        }
        String authorization = attributes.getRequest().getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization != null) {
            template.header(HttpHeaders.AUTHORIZATION, authorization);
        }
    }
}
