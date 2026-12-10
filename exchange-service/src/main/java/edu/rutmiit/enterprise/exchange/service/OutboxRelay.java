package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.events.MessagingTopology;
import edu.rutmiit.enterprise.exchange.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final OutboxEventRepository repository;
    private final RabbitTemplate rabbit;
    private final ObservationRegistry observations;
    private final MeterRegistry meters;
    private final AtomicLong pendingCount = new AtomicLong(-1);
    private final AtomicReference<Instant> oldestPending = new AtomicReference<>();

    public OutboxRelay(OutboxEventRepository repository, RabbitTemplate rabbit,
                       ObservationRegistry observations, MeterRegistry meters) {
        this.repository = repository;
        this.rabbit = rabbit;
        this.observations = observations;
        this.meters = meters;
        Gauge.builder("exchange.outbox.pending", pendingCount,
                        value -> value.get() < 0 ? Double.NaN : value.get())
                .register(meters);
        Gauge.builder("exchange.outbox.oldest.age", oldestPending, value -> {
            if (pendingCount.get() < 0) { return Double.NaN; }
            Instant oldest = value.get();
            return oldest == null ? 0 : Math.max(0, Duration.between(oldest, Instant.now()).toMillis() / 1000.0);
        }).baseUnit("seconds").register(meters);
    }

    @Scheduled(fixedDelayString = "${app.outbox.fixed-delay:1000}")
    public void publishBatch() {
        for (UUID eventId : repository.pending()) {
            if (Thread.currentThread().isInterrupted()) { return; }
            Observation.createNotStarted("outbox.publish", observations)
                    .observe(() -> publishOne(eventId));
        }
        // SQL выполняется фоновым проходом, а не потоком опроса Prometheus.
        oldestPending.set(repository.oldestPending());
        pendingCount.set(repository.countPending());
    }

    // Сетевое ожидание не удерживает транзакцию БД. Повтор возможен и предусмотрен контрактом.
    public void publishOne(UUID eventId) {
        var claimed = repository.claim(eventId);
        if (claimed.isEmpty()) { return; }
        var event = claimed.get();
        try {
            CorrelationData correlation = new CorrelationData(eventId.toString());
            rabbit.convertAndSend(MessagingTopology.DOMAIN_EXCHANGE, event.routingKey(), event.payload(),
                    message -> {
                        var properties = message.getMessageProperties();
                        properties.setContentType("application/json");
                        properties.setContentEncoding("UTF-8");
                        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                        properties.setMessageId(eventId.toString());
                        return message;
                    }, correlation);
            var confirm = correlation.getFuture().get(5, TimeUnit.SECONDS);
            if (!confirm.ack() || correlation.getReturned() != null) {
                throw new IllegalStateException("Публикация не подтверждена или сообщение возвращено");
            }
            repository.markPublished(eventId);
            meters.counter("exchange.outbox.publications", "result", "confirmed").increment();
            log.atInfo().addKeyValue("event", "outbox.published").addKeyValue("eventId", eventId)
                    .log("Брокер подтвердил публикацию");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            meters.counter("exchange.outbox.publications", "result", "retry").increment();
            log.atWarn().addKeyValue("event", "outbox.retry").addKeyValue("eventId", eventId)
                    .addKeyValue("failureType", failure.getClass().getSimpleName())
                    .addKeyValue("attempt", event.attempts()).log("Публикация будет повторена");
        }
    }
}
