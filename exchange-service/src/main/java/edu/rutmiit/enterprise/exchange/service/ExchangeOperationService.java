package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.exchange.api.ApiException;
import edu.rutmiit.enterprise.exchange.api.ExchangeRequest;
import edu.rutmiit.enterprise.exchange.api.ExchangeResponse;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class ExchangeOperationService {
    private static final String OPERATION = "currency-exchange-v1";
    private final JdbcTemplate jdbc;
    private final RateClient rates;
    private final ExchangeCompletedEvents events;

    public ExchangeOperationService(JdbcTemplate jdbc, RateClient rates, ExchangeCompletedEvents events) {
        this.jdbc = jdbc;
        this.rates = rates;
        this.events = events;
    }

    public record Result(ExchangeResponse exchange, boolean replayed) {}
    private record Stored(String fingerprint, String state, UUID id, String from, String to,
                          BigDecimal amount, BigDecimal rate, BigDecimal converted, Instant createdAt,
                          boolean expired) {}

    @Transactional(isolation = Isolation.READ_COMMITTED, timeout = 5)
    public Result exchange(String principal, UUID key, ExchangeRequest rawRequest) {
        if (principal == null || principal.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "В токене отсутствует идентификатор пользователя");
        }
        String from = rawRequest.fromCurrency().toUpperCase(java.util.Locale.ROOT);
        String to = rawRequest.toCurrency().toUpperCase(java.util.Locale.ROOT);
        BigDecimal amount = rawRequest.amount().setScale(2, RoundingMode.HALF_EVEN);
        String fingerprint = fingerprint(from + "|" + to + "|" + amount.toPlainString());
        jdbc.execute("SET LOCAL lock_timeout = '1500ms'");
        jdbc.execute("SET LOCAL statement_timeout = '3000ms'");

        int claimed;
        try {
            claimed = jdbc.update("""
                INSERT INTO exchange_idempotency(principal_id, operation, operation_key, request_fingerprint, state)
                VALUES (?, ?, ?, ?, 'IN_PROGRESS') ON CONFLICT DO NOTHING
                """, principal, OPERATION, key, fingerprint);
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && "55P03".equals(sql.getSQLState())) {
                throw new ApiException(HttpStatus.CONFLICT, "Обмен с этим ключом ещё обрабатывается; повторите тот же запрос позже");
            }
            throw failure;
        }

        if (claimed == 0) {
            Stored stored = jdbc.queryForObject("""
                    SELECT request_fingerprint, state, exchange_id, from_currency, to_currency, amount,
                           exchange_rate, exchanged_amount, created_at, expires_at <= clock_timestamp()
                    FROM exchange_idempotency
                    WHERE principal_id = ? AND operation = ? AND operation_key = ?
                    """, (row, index) -> new Stored(row.getString(1), row.getString(2),
                    row.getObject(3, UUID.class), row.getString(4), row.getString(5), row.getBigDecimal(6),
                    row.getBigDecimal(7), row.getBigDecimal(8), row.getTimestamp(9) == null ? null : row.getTimestamp(9).toInstant(), row.getBoolean(10)),
                    principal, OPERATION, key);
            if (stored == null) throw new ApiException(HttpStatus.GONE, "Срок действия ключа обмена истёк");
            if (stored.expired()) throw new ApiException(HttpStatus.GONE, "Срок действия ключа обмена истёк");
            if (!stored.fingerprint().equals(fingerprint)) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "Этот ключ уже использован с другими параметрами обмена");
            }
            if (!"COMPLETED".equals(stored.state())) {
                throw new ApiException(HttpStatus.CONFLICT, "Обмен с этим ключом ещё выполняется");
            }
            return new Result(toResponse(stored.id(), stored.from(), stored.to(), stored.amount(),
                    stored.rate(), stored.converted(), stored.createdAt()), true);
        }

        BigDecimal rate = crossRate(from, to);
        BigDecimal converted = amount.multiply(rate).setScale(2, RoundingMode.HALF_EVEN);
        UUID exchangeId = UUID.randomUUID();
        Instant createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        jdbc.update("""
                INSERT INTO exchange_operations(id, principal_id, from_currency, to_currency, amount,
                                                exchange_rate, exchanged_amount, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, exchangeId, principal, from, to, amount, rate, converted, Timestamp.from(createdAt));
        int completed = jdbc.update("""
                UPDATE exchange_idempotency SET state = 'COMPLETED', exchange_id = ?, from_currency = ?,
                    to_currency = ?, amount = ?, exchange_rate = ?, exchanged_amount = ?, created_at = ?
                WHERE principal_id = ? AND operation = ? AND operation_key = ?
                """, exchangeId, from, to, amount, rate, converted, Timestamp.from(createdAt), principal, OPERATION, key);
        if (completed != 1) throw new IllegalStateException("Не удалось сохранить результат обмена");
        var response = toResponse(exchangeId, from, to, amount, rate, converted, createdAt);
        events.append(response);
        return new Result(response, false);
    }

    private BigDecimal crossRate(String from, String to) {
        return rates.getExchangeRate(from, to).rate();
    }

    private static ExchangeResponse toResponse(UUID id, String from, String to, BigDecimal amount,
            BigDecimal rate, BigDecimal converted, Instant createdAt) {
        return new ExchangeResponse(id, from, to, amount, rate, converted, createdAt);
    }

    private static String fingerprint(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK должен предоставлять SHA-256", impossible);
        }
    }
}
