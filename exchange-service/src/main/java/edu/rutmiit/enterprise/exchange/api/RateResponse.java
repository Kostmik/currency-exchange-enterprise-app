package edu.rutmiit.enterprise.exchange.api;

import java.math.BigDecimal;
import java.time.Instant;

public record RateResponse(String currencyCode, String baseCurrency, BigDecimal rate, Instant asOf,
                           boolean degraded, String reason) {
    public RateResponse(String currencyCode, String baseCurrency, BigDecimal rate, Instant asOf) {
        this(currencyCode, baseCurrency, rate, asOf, false, null);
    }

    public static RateResponse unavailable(String currencyCode, String reason) {
        return new RateResponse(currencyCode, "USD", null, null, true, reason);
    }
}
