package edu.rutmiit.enterprise.exchange;

import edu.rutmiit.enterprise.exchange.api.ApiException;
import edu.rutmiit.enterprise.exchange.api.ExchangeRequest;
import edu.rutmiit.enterprise.exchange.api.RateResponse;
import edu.rutmiit.enterprise.exchange.service.ExchangeOperationService;
import edu.rutmiit.enterprise.exchange.service.ExchangeCompletedEvents;
import edu.rutmiit.enterprise.exchange.repository.OutboxEventRepository;
import io.micrometer.tracing.Tracer;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.json.JsonMapper;
import edu.rutmiit.enterprise.exchange.service.RateClient;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@Testcontainers(disabledWithoutDocker = true)
class ExchangeIdempotencyIntegrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @Test
    void aRepeatedExchangeReturnsTheStoredResultAndCannotCreateASecondOperation() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        var dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(dataSource);
        var rates = mock(RateClient.class);
        when(rates.getExchangeRate("USD", "EUR")).thenReturn(
                new RateResponse("EUR", "USD", new BigDecimal("0.920000"), Instant.now()));
        var outbox = new OutboxEventRepository(jdbc);
        var events = new ExchangeCompletedEvents(outbox, JsonMapper.builder().build(), mock(Tracer.class));
        var service = new ExchangeOperationService(jdbc, rates, events);
        var transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        UUID key = UUID.randomUUID();
        var request = new ExchangeRequest("USD", "EUR", new BigDecimal("100.00"));

        var first = transactions.execute(status -> service.exchange("customer-1", key, request));
        when(rates.getExchangeRate("USD", "EUR"))
                .thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "Курсы недоступны"));
        var replay = transactions.execute(status -> service.exchange("customer-1", key, request));

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.exchange().exchangeId()).isEqualTo(first.exchange().exchangeId());
        assertThat(replay.exchange().exchangedAmount()).isEqualByComparingTo("92.00");
        assertThatThrownBy(() -> transactions.execute(status -> service.exchange("customer-1", key,
                new ExchangeRequest("USD", "RUB", new BigDecimal("100.00")))))
                .isInstanceOf(ApiException.class)
                .satisfies(error -> assertThat(((ApiException) error).getStatus().value()).isEqualTo(422));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM exchange_operations", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM outbox_events WHERE event_type = 'exchange.completed.v1'
                AND payload::jsonb->'data'->>'exchangeId' = ?
                """, Integer.class, first.exchange().exchangeId().toString())).isOne();

        UUID failedKey = UUID.randomUUID();
        assertThatThrownBy(() -> transactions.execute(status -> service.exchange("customer-1", failedKey, request)))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM exchange_idempotency WHERE operation_key = ?", Integer.class, failedKey)).isZero();
        assertThat(outbox.countPending()).isOne();

        org.mockito.Mockito.doReturn(new RateResponse("EUR", "USD", new BigDecimal("0.920000"), Instant.now()))
                .when(rates).getExchangeRate("USD", "EUR");
        jdbc.execute("ALTER TABLE outbox_events ADD CONSTRAINT reject_new_event CHECK (attempt_count < 0) NOT VALID");
        try {
            assertThatThrownBy(() -> transactions.execute(status -> service.exchange("customer-1", failedKey, request)))
                    .isInstanceOf(DataIntegrityViolationException.class);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM exchange_idempotency WHERE operation_key = ?", Integer.class, failedKey)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM exchange_operations", Integer.class)).isOne();
            assertThat(outbox.countPending()).isOne();
        } finally {
            jdbc.execute("ALTER TABLE outbox_events DROP CONSTRAINT reject_new_event");
        }
        UUID pending = outbox.pending().getFirst();
        assertThat(outbox.claim(pending)).isPresent();
        assertThat(outbox.claim(pending)).isEmpty();
    }
}
