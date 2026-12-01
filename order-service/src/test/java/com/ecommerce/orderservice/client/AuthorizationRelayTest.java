package com.ecommerce.orderservice.client;

import feign.RequestTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

class AuthorizationRelayTest {

    private final AuthorizationRelay relay = new AuthorizationRelay();

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static void incoming(String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @Test
    void theUsersTokenGoesAlong() {
        incoming("Bearer abc");
        RequestTemplate template = new RequestTemplate();

        relay.apply(template);

        assertThat(template.headers().get("Authorization")).containsExactly("Bearer abc");
    }

    @Test
    void nothingToForwardOutsideARequestOrWithoutAToken() {
        RequestTemplate outside = new RequestTemplate();
        relay.apply(outside);
        assertThat(outside.headers()).doesNotContainKey("Authorization");

        incoming(null);
        RequestTemplate anonymous = new RequestTemplate();
        relay.apply(anonymous);
        assertThat(anonymous.headers()).doesNotContainKey("Authorization");
    }

    @Test
    void anExplicitHeaderIsKept() {
        incoming("Bearer abc");
        RequestTemplate template = new RequestTemplate().header("Authorization", "Bearer explicit");

        relay.apply(template);

        assertThat(template.headers().get("Authorization")).containsExactly("Bearer explicit");
    }
}
