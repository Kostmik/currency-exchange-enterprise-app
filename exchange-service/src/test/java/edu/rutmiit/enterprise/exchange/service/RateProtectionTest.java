package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.exchange.config.ResilienceSettings;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateProtectionTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @AfterEach
    void closeRegistry() {
        registry.close();
    }

    @Test
    void opensAfterFiveFailuresThenClosesAfterTwoProbes() {
        var guard = guard(2, 100, registry);
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> guard.execute(() -> {
                throw new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE);
            })).isInstanceOfSatisfying(RateProtection.Unavailable.class,
                    failure -> assertThat(failure.reason()).isEqualTo(RateProtection.Reason.DEPENDENCY_UNAVAILABLE));
        }
        var calls = new AtomicInteger();
        assertThatThrownBy(() -> guard.execute(calls::incrementAndGet))
                .isInstanceOfSatisfying(RateProtection.Unavailable.class,
                         failure -> assertThat(failure.reason()).isEqualTo(RateProtection.Reason.CIRCUIT_OPEN));
        assertThat(calls).hasValue(0);
        guard.breaker().transitionToHalfOpenState();
        assertThat(guard.execute(calls::incrementAndGet)).isOne();
        assertThat(guard.breaker().getState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        assertThat(guard.execute(calls::incrementAndGet)).isEqualTo(2);
        assertThat(guard.breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void authorizationAndBadInputStayErrorsAndAreExcludedFromBreakerStatistics() {
        var guard = guard(2, 100, registry);
        for (var status : new HttpStatus[]{HttpStatus.BAD_REQUEST, HttpStatus.UNAUTHORIZED,
                HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND}) {
            assertThatThrownBy(() -> guard.execute(() -> { throw new HttpClientErrorException(status); }))
                    .isInstanceOf(HttpClientErrorException.class);
        }
        assertThat(guard.breaker().getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void saturationAndRateLimitRejectLocally() throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            var guard = guard(1, 2, registry);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var held = worker.submit(() -> guard.execute(() -> {
                entered.countDown();
                try { return release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> guard.execute(() -> { throw new AssertionError("upstream called"); }))
                        .isInstanceOfSatisfying(RateProtection.Unavailable.class,
                                failure -> assertThat(failure.reason()).isEqualTo(RateProtection.Reason.CAPACITY_LIMIT));
                assertThatThrownBy(() -> guard.execute(() -> { throw new AssertionError("upstream called"); }))
                        .isInstanceOfSatisfying(RateProtection.Unavailable.class,
                                failure -> assertThat(failure.reason()).isEqualTo(RateProtection.Reason.RATE_LIMIT));
            } finally {
                release.countDown();
            }
            assertThat(held.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(guard.bulkhead().getMetrics().getAvailableConcurrentCalls()).isOne();
            assertThat(guard.breaker().getMetrics().getNumberOfFailedCalls()).isZero();
        }
    }

    private RateProtection guard(int capacity, int permits, SimpleMeterRegistry registry) {
        return new RateProtection(new ResilienceSettings(10, 5, 50, Duration.ofSeconds(10), 2, capacity,
                permits, Duration.ofMinutes(1)), registry);
    }
}

