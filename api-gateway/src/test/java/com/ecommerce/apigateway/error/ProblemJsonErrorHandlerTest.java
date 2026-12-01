package com.ecommerce.apigateway.error;

import io.netty.channel.ConnectTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ResponseStatusException;
import reactor.test.StepVerifier;

import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

class ProblemJsonErrorHandlerTest {

    private final ProblemJsonErrorHandler handler = new ProblemJsonErrorHandler();

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/api/order/1"));
    }

    @Test
    void statusMapping() {
        assertThat(ProblemJsonErrorHandler.statusFor(new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT)))
                .isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(ProblemJsonErrorHandler.statusFor(new ConnectTimeoutException("connection timed out: 10.0.0.7:8084")))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ProblemJsonErrorHandler.statusFor(new RuntimeException(new UnknownHostException("order-service"))))
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ProblemJsonErrorHandler.statusFor(new RuntimeException(new TimeoutException())))
                .isEqualTo(HttpStatus.GATEWAY_TIMEOUT);
        assertThat(ProblemJsonErrorHandler.statusFor(new IllegalStateException("boom")))
                .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    @Test
    void unexpectedErrorIsAProblemWithoutTheExceptionMessage() {
        MockServerWebExchange exchange = exchange();

        StepVerifier.create(handler.handle(exchange, new IllegalStateException("secret internals at 10.0.0.7")))
                .verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body)
                .contains("\"status\":500", "\"detail\":\"Unexpected error\"", "\"instance\":\"/api/order/1\"")
                .doesNotContain("secret", "10.0.0.7");
    }

    @Test
    void reasonOfAClientErrorIsNotEchoed() {
        MockServerWebExchange exchange = exchange();

        StepVerifier.create(handler.handle(exchange,
                new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, "internal route detail"))).verifyComplete();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"detail\":\"Method Not Allowed\"")
                .doesNotContain("internal route detail");
    }

    @Test
    void committedResponseIsLeftAlone() {
        MockServerWebExchange exchange = exchange();
        exchange.getResponse().setComplete().block();
        IllegalStateException error = new IllegalStateException("late");

        StepVerifier.create(handler.handle(exchange, error)).verifyErrorMatches(e -> e == error);
    }
}
