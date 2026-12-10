package edu.rutmiit.enterprise.events;

public final class MessagingTopology {
    public static final String DOMAIN_EXCHANGE = "currency.domain.v1";
    public static final String AUDIT_QUEUE = "currency.audit.v1";
    public static final String AUDIT_DLQ = "currency.audit.dlq.v1";
    public static final String AUDIT_ROUTING_PATTERN = "exchange.completed.v1";

    private MessagingTopology() {
    }
}
