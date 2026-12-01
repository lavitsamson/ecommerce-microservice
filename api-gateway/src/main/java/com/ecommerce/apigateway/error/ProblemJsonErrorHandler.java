package com.ecommerce.apigateway.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebExceptionHandler;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

/**
 * Errors raised by the gateway itself (a service that does not answer in time, has no running
 * instance or refuses the connection, an unknown path) as RFC 9457 problem responses, like every
 * service behind it. Without this, Spring Boot's default handler answers with its own JSON shape.
 * <p>
 * The detail is a fixed text per status, never an exception message: those name internal hosts,
 * ports and service ids. Responses from the services themselves pass through unchanged, and the
 * authentication filter writes its own 401/403 answers.
 * <p>
 * Runs before Boot's {@code DefaultErrorWebExceptionHandler} ({@code @Order(-1)}).
 */
@Component
@Order(-2)
public class ProblemJsonErrorHandler implements WebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemJsonErrorHandler.class);

    static final String UNAVAILABLE = "A required service is unavailable. Please try again later.";
    static final String TIMEOUT = "The service did not respond in time. Please try again later.";
    static final String UNEXPECTED = "Unexpected error";

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // Part of the answer is already on its way; nothing can be rewritten.
            return Mono.error(ex);
        }

        HttpStatusCode status = statusFor(ex);
        logError(exchange, status, ex);

        return ProblemResponse.write(exchange, status, detailFor(status));
    }

    /**
     * The gateway's own timeouts and "no instance" errors arrive as {@link ResponseStatusException}
     * (504 and 503). A refused or timed-out connection arrives as a plain {@link ConnectException}
     * (Netty's connect timeout is one too), which Boot would turn into a 500.
     */
    static HttpStatusCode statusFor(Throwable ex) {
        if (ex instanceof ResponseStatusException rse) {
            return rse.getStatusCode();
        }
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof NoRouteToHostException
                    || t instanceof UnknownHostException) {
                return HttpStatus.SERVICE_UNAVAILABLE;
            }
            if (t instanceof TimeoutException) {
                return HttpStatus.GATEWAY_TIMEOUT;
            }
        }
        return HttpStatus.INTERNAL_SERVER_ERROR;
    }

    static String detailFor(HttpStatusCode status) {
        if (status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()
                || status.value() == HttpStatus.BAD_GATEWAY.value()) {
            return UNAVAILABLE;
        }
        if (status.value() == HttpStatus.GATEWAY_TIMEOUT.value()) {
            return TIMEOUT;
        }
        return status.is4xxClientError() ? ProblemResponse.title(status) : UNEXPECTED;
    }

    private static void logError(ServerWebExchange exchange, HttpStatusCode status, Throwable ex) {
        String request = exchange.getRequest().getMethod() + " " + exchange.getRequest().getPath().value();
        if (status.value() == HttpStatus.INTERNAL_SERVER_ERROR.value()) {
            log.error("Unhandled error for {}", request, ex);
        } else if (status.is5xxServerError()) {
            log.warn("{} for {}: {}", status.value(), request, ex.toString());
        } else {
            log.debug("{} for {}: {}", status.value(), request, ex.toString());
        }
    }
}
