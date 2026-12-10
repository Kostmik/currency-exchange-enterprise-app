package edu.rutmiit.enterprise.exchange;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.DriverManager;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class SchemaMigrationTest {
    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.6-alpine");

    @Test
    void migrationsCreateExchangeTablesAndRemoveThePreviousDomainSchema() throws Exception {
        Flyway flyway = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()).locations("classpath:db/migration").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(8);
        try (var connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement();
             var result = statement.executeQuery("""
                     SELECT table_name FROM information_schema.tables
                     WHERE table_schema = 'public'
                     """)) {
            var tables = new java.util.HashSet<String>();
            while (result.next()) tables.add(result.getString(1));
            assertThat(tables).contains("exchange_operations", "exchange_idempotency", "outbox_events",
                    "legacy_authors", "legacy_books", "legacy_author_idempotency")
                    .doesNotContain("authors", "books", "author_idempotency");
        }
    }
}
