package edu.rutmiit.enterprise.exchange.service;

import edu.rutmiit.enterprise.events.EventEnvelope;
import edu.rutmiit.enterprise.events.EventTypes;
import edu.rutmiit.enterprise.exchange.api.ExchangeResponse;
import edu.rutmiit.enterprise.exchange.repository.OutboxEventRepository;
import io.micrometer.tracing.Tracer;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.UUID;

@Component
public class ExchangeCompletedEvents {
    private final OutboxEventRepository outbox;
    private final ObjectMapper json;
    private final Tracer tracer;

    public ExchangeCompletedEvents(OutboxEventRepository outbox, ObjectMapper json, Tracer tracer) {
        this.outbox = outbox;
        this.json = json;
        this.tracer = tracer;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(ExchangeResponse exchange) {
        String requestId = MDC.get("requestId");
        if (requestId == null) { requestId = UUID.randomUUID().toString(); }
        String traceparent = null;
        var span = tracer.currentSpan();
        if (span != null) {
            var context = span.context();
            traceparent = "00-" + context.traceId() + "-" + context.spanId()
                    + (Boolean.TRUE.equals(context.sampled()) ? "-01" : "-00");
        }
        var event = new EventEnvelope(UUID.randomUUID(), EventTypes.EXCHANGE_COMPLETED, "1.0", exchange.createdAt(),
                "exchange/" + exchange.exchangeId(), requestId, traceparent,
                Map.of("exchangeId", exchange.exchangeId().toString(),
                        "fromCurrency", exchange.fromCurrency(), "toCurrency", exchange.toCurrency(),
                        "amount", exchange.amount().toPlainString(), "rate", exchange.rate().toPlainString(),
                        "exchangedAmount", exchange.exchangedAmount().toPlainString()));
        outbox.append(event.eventId(), event.eventType(), json.writeValueAsString(event), event.occurredAt());
    }
}

