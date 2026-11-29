package com.ecommerce.orderservice.client;

import feign.RetryableException;
import feign.Retryer;

import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;

/**
 * Retries a Feign call only if the connection could not be opened, e.g. an instance that just
 * stopped but is still listed in Eureka. Every attempt goes through the load balancer again, so
 * it can reach another instance. The request never reached the other service, so a retry cannot
 * repeat a side effect. Read timeouts are not retried: that would multiply the wait.
 */
public class ConnectFailureRetryer implements Retryer {

    static final int MAX_ATTEMPTS = 3;
    static final long BACKOFF_MILLIS = 100;

    private int attempt = 1;

    @Override
    public void continueOrPropagate(RetryableException e) {
        if (attempt >= MAX_ATTEMPTS || !isConnectFailure(e)) {
            throw e;
        }
        try {
            Thread.sleep(BACKOFF_MILLIS * attempt);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw e;
        }
        attempt++;
    }

    static boolean isConnectFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof ConnectException || t instanceof NoRouteToHostException
                    || t instanceof UnknownHostException) {
                return true;
            }
        }
        return false;
    }

    /** Feign clones the retryer for every request, so the attempt counter is per call. */
    @Override
    public Retryer clone() {
        return new ConnectFailureRetryer();
    }
}
