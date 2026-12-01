package com.ecommerce.apigateway.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.handler.TracingObservationHandler;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.Optional;

/**
 * Returns the request's trace id in {@code X-Trace-Id}, on every response including errors, so a
 * client can quote it and the whole request (gateway, services, Kafka) can be found in Zipkin.
 * The id is read from the server observation the framework started for this exchange.
 */
@Component
public class TraceIdResponseHeaderFilter implements WebFilter {

    public static final String TRACE_ID_HEADER = "X-Trace-Id";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        traceId(exchange).ifPresent(id -> exchange.getResponse().getHeaders().set(TRACE_ID_HEADER, id));
        return chain.filter(exchange);
    }

    static Optional<String> traceId(ServerWebExchange exchange) {
        return ServerRequestObservationContext.findCurrent(exchange.getAttributes())
                .map(context -> context.<TracingObservationHandler.TracingContext>get(TracingObservationHandler.TracingContext.class))
                .map(TracingObservationHandler.TracingContext::getSpan)
                .map(Span::context)
                .map(context -> context.traceId());
    }
}
