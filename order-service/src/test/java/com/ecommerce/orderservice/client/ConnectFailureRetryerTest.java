package com.ecommerce.orderservice.client;

import feign.Request;
import feign.RetryableException;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnectFailureRetryerTest {

    private static final Request REQUEST = Request.create(Request.HttpMethod.GET, "http://inventory-service/x",
            Map.of(), null, StandardCharsets.UTF_8, null);

    private static RetryableException failure(Throwable cause) {
        return new RetryableException(-1, cause.getMessage(), Request.HttpMethod.GET, cause, (Long) null, REQUEST);
    }

    @Test
    void retriesConnectionFailuresUpToTheLimit() {
        ConnectFailureRetryer retryer = new ConnectFailureRetryer();
        RetryableException refused = failure(new ConnectException("Connection refused"));

        for (int i = 1; i < ConnectFailureRetryer.MAX_ATTEMPTS; i++) {
            assertThatCode(() -> retryer.continueOrPropagate(refused)).doesNotThrowAnyException();
        }
        assertThatThrownBy(() -> retryer.continueOrPropagate(refused)).isSameAs(refused);
    }

    @Test
    void doesNotRetryReadTimeouts() {
        RetryableException timeout = failure(new SocketTimeoutException("Read timed out"));

        assertThatThrownBy(() -> new ConnectFailureRetryer().continueOrPropagate(timeout)).isSameAs(timeout);
    }

    @Test
    void everyCloneStartsAFreshCount() {
        ConnectFailureRetryer retryer = new ConnectFailureRetryer();
        RetryableException refused = failure(new ConnectException("Connection refused"));
        retryer.continueOrPropagate(refused);
        retryer.continueOrPropagate(refused);

        assertThat(retryer.clone()).isNotSameAs(retryer);
        assertThatCode(() -> retryer.clone().continueOrPropagate(refused)).doesNotThrowAnyException();
    }
}
