package edu.rutmiit.enterprise.exchange.service;


import edu.rutmiit.enterprise.exchange.config.ResilienceSettings;
import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.function.Supplier;

@Component
@Profile("!session-auth")
@EnableConfigurationProperties(ResilienceSettings.class)
public class RateProtection {
    public enum Reason { CIRCUIT_OPEN, CAPACITY_LIMIT, RATE_LIMIT,
        DEPENDENCY_TIMEOUT, DEPENDENCY_UNAVAILABLE, BUDGET_EXHAUSTED }

    private static final Logger log = LoggerFactory.getLogger(RateProtection.class);
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;
    private final RateLimiter limiter;
    private final Map<String, Counter> results;

    public RateProtection(ResilienceSettings settings, MeterRegistry registry) {
        breaker = CircuitBreaker.of("rates", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.windowSize()).minimumNumberOfCalls(settings.minimumCalls())
                .failureRateThreshold(settings.failureThreshold())
                .waitDurationInOpenState(settings.openWait())
                .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                // Ошибки запроса и настройки не становятся ни успехами, ни отказами зависимости.
                .ignoreException(failure -> !dependencyFailure(failure)).build());
        bulkhead = Bulkhead.of("rates", BulkheadConfig.custom()
                .maxConcurrentCalls(settings.maxConcurrentCalls()).maxWaitDuration(Duration.ZERO).build());
        limiter = RateLimiter.of("rates", RateLimiterConfig.custom()
                .limitForPeriod(settings.limitForPeriod()).limitRefreshPeriod(settings.limitRefreshPeriod())
                .timeoutDuration(Duration.ZERO).build());
        var counters = new HashMap<String, Counter>();
        counters.put("success", registry.counter("exchange.rates.results", "outcome", "success"));
        for (Reason reason : Reason.values()) {
            counters.put(reason.name(), registry.counter("exchange.rates.results", "outcome", reason.name()));
        }
        results = Map.copyOf(counters);
        for (CircuitBreaker.State state : List.of(CircuitBreaker.State.CLOSED, CircuitBreaker.State.OPEN,
                CircuitBreaker.State.HALF_OPEN)) {
            Gauge.builder("exchange.rates.breaker.state", breaker, value -> value.getState() == state ? 1 : 0)
                    .tag("state", state.name().toLowerCase(java.util.Locale.ROOT)).register(registry);
        }
        Gauge.builder("exchange.rates.bulkhead.available", bulkhead,
                value -> value.getMetrics().getAvailableConcurrentCalls()).register(registry);
        breaker.getEventPublisher().onStateTransition(event -> {
            String from = event.getStateTransition().getFromState().name();
            String to = event.getStateTransition().getToState().name();
            registry.counter("exchange.rates.breaker.transitions", "from", from, "to", to).increment();
            log.atInfo().addKeyValue("event", "rates.breaker.transition")
                    .addKeyValue("from", from).addKeyValue("to", to).log("Изменилось состояние защиты курсов");
        });
    }

    public <T> T execute(Supplier<T> request) {
        try {
            // request получает токен и выполняет HTTP с ограниченными повторами внутри выделенного слота.
            // Локальные отказы не попадают в статистику breaker. Слот удерживается до конца повторов.
            T response = limiter.executeSupplier(() -> bulkhead.executeSupplier(() ->
                    breaker.executeSupplier(request)));
            results.get("success").increment();
            return response;
        } catch (RuntimeException failure) {
            Reason reason = reason(failure);
            if (reason == null) { throw failure; }
            results.get(reason.name()).increment();
            log.atWarn().addKeyValue("event", "rates.degraded")
                    .addKeyValue("reason", reason.name()).log("Сервис курсов временно недоступен");
            throw new Unavailable(reason, failure);
        }
    }

    static final class Unavailable extends RuntimeException {
        private final Reason reason;

        Unavailable(Reason reason, Throwable cause) {
            super(reason.name(), cause);
            this.reason = reason;
        }

        Reason reason() { return reason; }
    }

    private static Reason reason(Throwable failure) {
        if (failure instanceof CallNotPermittedException) { return Reason.CIRCUIT_OPEN; }
        if (failure instanceof BulkheadFullException) { return Reason.CAPACITY_LIMIT; }
        if (failure instanceof RequestNotPermitted) { return Reason.RATE_LIMIT; }
        if (failure instanceof TimeBudget.Exhausted) { return Reason.BUDGET_EXHAUSTED; }
        if (!dependencyFailure(failure)) { return null; }
        return HttpFailures.result(failure).equals("timeout")
                ? Reason.DEPENDENCY_TIMEOUT : Reason.DEPENDENCY_UNAVAILABLE;
    }

    static boolean dependencyFailure(Throwable failure) {
        if (Thread.currentThread().isInterrupted()) { return false; }
        if (failure instanceof TimeBudget.Exhausted) { return true; }
        if (failure instanceof RestClientResponseException response) {
            return response.getStatusCode().is5xxServerError() || response.getStatusCode().value() == 429;
        }
        return HttpFailures.retryable(failure);
    }

    CircuitBreaker breaker() { return breaker; }
    Bulkhead bulkhead() { return bulkhead; }
}
