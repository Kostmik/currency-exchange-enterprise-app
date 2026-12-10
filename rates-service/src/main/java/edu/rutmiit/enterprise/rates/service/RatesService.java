package edu.rutmiit.enterprise.rates.service;

import edu.rutmiit.enterprise.rates.api.RateController.RateResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Service
public class RatesService {
    private static final Logger log = LoggerFactory.getLogger(RatesService.class);
    private static final Map<String, BigDecimal> USD_RATES = Map.of(
            "USD", new BigDecimal("1.000000"), "EUR", new BigDecimal("0.920000"),
            "RUB", new BigDecimal("91.500000"), "GBP", new BigDecimal("0.790000"));
    private final DiagnosticMode diagnostics;
    private final MeterRegistry registry;
    private final AtomicInteger active = new AtomicInteger();
    private final Counter success;
    private final Counter failure;
    private final Timer successTimer;
    private final Timer failureTimer;

    public RatesService(DiagnosticMode diagnostics, MeterRegistry registry) {
        this.diagnostics = diagnostics;
        this.registry = registry;
        success = registry.counter("rates.requests", "result", "success");
        failure = registry.counter("rates.requests", "result", "failure");
        successTimer = timer("success");
        failureTimer = timer("failure");
        Gauge.builder("rates.active", active, AtomicInteger::get).register(registry);
    }

    private Timer timer(String result) {
        return Timer.builder("rates.processing").tag("result", result)
                .serviceLevelObjectives(Duration.ofMillis(500), Duration.ofSeconds(1))
                .publishPercentileHistogram().register(registry);
    }

    public RateResponse rate(String rawCode) {
        active.incrementAndGet();
        Timer.Sample sample = Timer.start(registry);
        boolean ok = false;
        try {
            diagnostics.beforeCall();
            String code = rawCode.toUpperCase(java.util.Locale.ROOT);
            BigDecimal rate = USD_RATES.get(code);
            if (rate == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Валюта не поддерживается");
            ok = true;
            log.atInfo().addKeyValue("event", "rates.quote.completed").addKeyValue("currency", code)
                    .log("Exchange rate returned");
            return new RateResponse(code, "USD", rate, Instant.now());
        } catch (RuntimeException error) {
            log.atWarn().addKeyValue("event", "rates.quote.failed").addKeyValue("failureType", error.getClass().getSimpleName())
                    .log("Exchange rate request failed");
            throw error;
        } finally {
            sample.stop(ok ? successTimer : failureTimer);
            (ok ? success : failure).increment();
            active.decrementAndGet();
        }
    }

    public RateResponse exchangeRate(String rawFrom, String rawTo) {
        active.incrementAndGet();
        Timer.Sample sample = Timer.start(registry);
        boolean ok = false;
        try {
            diagnostics.beforeCall();
            String from = rawFrom.toUpperCase(java.util.Locale.ROOT);
            String to = rawTo.toUpperCase(java.util.Locale.ROOT);
            BigDecimal fromRate = USD_RATES.get(from);
            BigDecimal toRate = USD_RATES.get(to);
            if (fromRate == null || toRate == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Валюта не поддерживается");
            }
            BigDecimal crossRate = toRate.divide(fromRate, 12, java.math.RoundingMode.HALF_EVEN);
            ok = true;
            log.atInfo().addKeyValue("event", "rates.cross_quote.completed")
                    .addKeyValue("fromCurrency", from).addKeyValue("toCurrency", to)
                    .log("Cross exchange rate returned");
            return new RateResponse(to, from, crossRate, Instant.now());
        } catch (RuntimeException error) {
            log.atWarn().addKeyValue("event", "rates.cross_quote.failed")
                    .addKeyValue("failureType", error.getClass().getSimpleName())
                    .log("Cross exchange rate request failed");
            throw error;
        } finally {
            sample.stop(ok ? successTimer : failureTimer);
            (ok ? success : failure).increment();
            active.decrementAndGet();
        }
    }
}
