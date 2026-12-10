package edu.rutmiit.enterprise.exchange.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OutboxEventRepository {
    private final JdbcTemplate jdbc;

    public OutboxEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Publication(String routingKey, String payload, int attempts) {}

    public void append(UUID id, String eventType, String payload, Instant occurredAt) {
        jdbc.update("""
                INSERT INTO outbox_events(id, event_type, routing_key, payload, occurred_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, eventType, eventType, payload, Timestamp.from(occurredAt));
    }

    public List<UUID> pending() {
        return jdbc.query("""
                SELECT id FROM outbox_events
                WHERE published_at IS NULL AND next_attempt_at <= clock_timestamp()
                ORDER BY occurred_at, id LIMIT 50
                """, (row, index) -> row.getObject(1, UUID.class));
    }

    public Optional<Publication> claim(UUID id) {
        return jdbc.query("""
                UPDATE outbox_events
                SET attempt_count = attempt_count + 1,
                    next_attempt_at = clock_timestamp() + LEAST(30, 10 * (1 << LEAST(attempt_count, 2))) * INTERVAL '1 second'
                WHERE id = ? AND published_at IS NULL AND next_attempt_at <= clock_timestamp()
                RETURNING routing_key, payload, attempt_count
                """, (row, index) -> new Publication(row.getString(1), row.getString(2), row.getInt(3)),
                id).stream().findFirst();
    }

    public void markPublished(UUID id) {
        jdbc.update("UPDATE outbox_events SET published_at = clock_timestamp() WHERE id = ? AND published_at IS NULL", id);
    }

    public long countPending() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE published_at IS NULL", Long.class);
    }

    public Instant oldestPending() {
        Timestamp oldest = jdbc.queryForObject(
                "SELECT MIN(occurred_at) FROM outbox_events WHERE published_at IS NULL", Timestamp.class);
        return oldest == null ? null : oldest.toInstant();
    }
}

