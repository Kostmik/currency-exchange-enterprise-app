package edu.rutmiit.enterprise.audit;

import edu.rutmiit.enterprise.audit.service.AuditEventListener;
import edu.rutmiit.enterprise.events.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import tools.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties="management.server.port=0")
@Testcontainers(disabledWithoutDocker=true)
class AuditDeliveryIntegrationTest {
    @Container static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:17.6-alpine");
    @Container static final RabbitMQContainer BROKER = new RabbitMQContainer("rabbitmq:4.3.6-management-alpine");
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", DB::getJdbcUrl);
        r.add("spring.datasource.username", DB::getUsername);
        r.add("spring.datasource.password", DB::getPassword);
        r.add("spring.rabbitmq.host", BROKER::getHost);
        r.add("spring.rabbitmq.port", () -> BROKER.getMappedPort(5672));
        r.add("spring.rabbitmq.username", () -> "guest");
        r.add("spring.rabbitmq.password", () -> "guest");
    }
    @Autowired AuditEventListener listener;
    @Autowired JdbcTemplate jdbc;
    @Autowired RabbitTemplate rabbit;
    @Autowired ObjectMapper json;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private EventEnvelope event() {
        UUID exchange = UUID.randomUUID();
        return new EventEnvelope(UUID.randomUUID(), EventTypes.EXCHANGE_COMPLETED, "1.0", Instant.now(),
                "exchange/" + exchange, UUID.randomUUID().toString(), null,
                Map.of("exchangeId", exchange.toString(), "fromCurrency", "USD", "toCurrency", "EUR",
                        "amount", "100.00", "rate", "0.920000", "exchangedAmount", "92.00"));
    }
    private Message message(EventEnvelope event) {
        var properties = new MessageProperties();
        properties.setContentType("application/json");
        return new Message(json.writeValueAsBytes(event), properties);
    }
    private int count(String table, String column, UUID id) {
        // Имена таблиц и столбцов задаёт только код теста.
        return jdbc.queryForObject("select count(*) from " + table + " where " + column + "=?", Integer.class, id);
    }
    private void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) { if (condition.getAsBoolean()) return; Thread.sleep(100); }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    @Test void duplicateBrokerDeliveriesProduceOneEffect() throws Exception {
        EventEnvelope event = event();
        double duplicatesBefore = meters.counter("exchange.audit.events", "result", "duplicate").count();
        for (int i=0;i<3;i++) rabbit.send(MessagingTopology.DOMAIN_EXCHANGE, EventTypes.EXCHANGE_COMPLETED, message(event));
        await(() -> count("audit_entries","id",event.eventId()) == 1);
        await(() -> meters.counter("exchange.audit.events", "result", "duplicate").count() >= duplicatesBefore + 2);
        assertThat(count("processed_messages","event_id",event.eventId())).isOne();
    }

    @Test void concurrentDeliveriesAreClaimedAtomically() throws Exception {
        EventEnvelope event = event();
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { start.await(); listener.consume(message(event)); return true; });
            var b = pool.submit(() -> { start.await(); listener.consume(message(event)); return true; });
            start.countDown(); a.get(10,TimeUnit.SECONDS); b.get(10,TimeUnit.SECONDS);
        }
        assertThat(count("audit_entries","id",event.eventId())).isOne();
        assertThat(count("processed_messages","event_id",event.eventId())).isOne();
    }

    @Test void effectFailureRollsBackInboxAndAllowsLaterRetry() {
        EventEnvelope event = event();
        jdbc.execute("alter table audit_entries add constraint test_reject_audit check (id <> '" + event.eventId() + "')");
        try {
            assertThatThrownBy(() -> listener.consume(message(event))).isInstanceOf(RuntimeException.class);
            assertThat(count("processed_messages","event_id",event.eventId())).isZero();
        } finally { jdbc.execute("alter table audit_entries drop constraint test_reject_audit"); }
        listener.consume(message(event));
        assertThat(count("audit_entries","id",event.eventId())).isOne();
    }

    @Test void unknownOptionalFieldIsAccepted() {
        var event = event();
        String payload = json.writeValueAsString(event);
        payload = payload.substring(0,payload.length()-1) + ",\"optionalProducerField\":\"value\"}";
        listener.consume(new Message(payload.getBytes(StandardCharsets.UTF_8), message(event).getMessageProperties()));
        assertThat(count("audit_entries","id",event.eventId())).isOne();
    }

    @Test void invalidPayloadIsDeadLetteredWithoutInboxEffect() throws Exception {
        var properties = new MessageProperties();
        properties.setContentType("application/json");
        rabbit.send(MessagingTopology.DOMAIN_EXCHANGE, EventTypes.EXCHANGE_COMPLETED,
                new Message("{\"invalid\":true}".getBytes(StandardCharsets.UTF_8),properties));
        Message dead = rabbit.receive(MessagingTopology.AUDIT_DLQ, 15000);
        assertThat(dead).isNotNull();
        assertThat(dead.getMessageProperties().getHeaders()).containsKey("x-death");
    }
}
