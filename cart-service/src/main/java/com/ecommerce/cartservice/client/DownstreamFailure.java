package com.ecommerce.cartservice.client;

import com.ecommerce.cartservice.exception.ServiceUnavailableException;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared by the Feign fallbacks. There is no safe substitute answer (an unchecked SKU or a guessed
 * price would be worse than an error), so a fallback fails fast with a clear exception instead.
 */
public final class DownstreamFailure {

    private static final Logger log = LoggerFactory.getLogger(DownstreamFailure.class);

    private DownstreamFailure() {
    }

    /** The exception a fallback throws for a failed call to {@code service}. */
    public static RuntimeException translate(String service, Throwable cause) {
        // 4xx: our request was rejected. Keep the original; it does not count against the circuit.
        if (cause instanceof FeignException.FeignClientException clientError) {
            return clientError;
        }
        if (cause instanceof CallNotPermittedException) {
            log.debug("Circuit open for {}, failing fast", service);
        } else {
            log.warn("Call to {} failed: {}", service, cause.toString());
        }
        return new ServiceUnavailableException(service, cause);
    }
}
