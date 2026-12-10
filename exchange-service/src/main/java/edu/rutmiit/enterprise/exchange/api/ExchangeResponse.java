package edu.rutmiit.enterprise.exchange.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record ExchangeResponse(UUID exchangeId, String fromCurrency, String toCurrency,
        BigDecimal amount, BigDecimal rate, BigDecimal exchangedAmount, Instant createdAt) {}
