package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class PaymentOutboxTraceMigrationIT extends IntegrationTest {
  private static final String DATABASE = "payments_outbox_trace_migration";

  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate admin;
  private JdbcTemplate jdbc;

  @BeforeEach
  void create_database() {
    admin.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
    admin.execute("CREATE DATABASE " + DATABASE);
    jdbc = new JdbcTemplate(dataSource());
  }

  @AfterEach
  void drop_database() {
    admin.execute("DROP DATABASE IF EXISTS " + DATABASE + " WITH (FORCE)");
  }

  @Test
  @DisplayName("Mensajes anteriores siguen publicándose")
  void should_keep_previous_messages_when_migrating_to_trace_context() {
    migrate("3");
    UUID event = UUID.randomUUID();
    UUID saga = UUID.randomUUID();
    insertOldRow(event, saga);

    migrate("4");

    assertThat(traceparent(event)).isNull();
    assertThat(message(event)).isNotNull();
    assertThat(column()).isTrue();
    insertOldRow(UUID.randomUUID(), UUID.randomUUID());
  }

  private void insertOldRow(UUID event, UUID saga) {
    jdbc.update(
        """
        insert into payments.checkout_reply_outbox (event_id, saga_id, occurred_at, message)
        values (?, ?, ?, '{}'::jsonb)
        """,
        event,
        saga,
        Timestamp.from(Instant.now()));
  }

  private boolean column() {
    return jdbc.queryForObject(
            """
            select count(*) from information_schema.columns
            where table_schema = 'payments' and table_name = 'checkout_reply_outbox'
              and column_name = 'traceparent'
            """,
            Integer.class)
        == 1;
  }

  private String traceparent(UUID event) {
    return jdbc.queryForObject(
        "select traceparent from payments.checkout_reply_outbox where event_id = ?",
        String.class,
        event);
  }

  private String message(UUID event) {
    return jdbc.queryForObject(
        "select message::text from payments.checkout_reply_outbox where event_id = ?",
        String.class,
        event);
  }

  private void migrate(String target) {
    Flyway.configure()
        .dataSource(dataSource())
        .locations("classpath:db/migration")
        .schemas("payments")
        .defaultSchema("payments")
        .target(MigrationVersion.fromVersion(target))
        .load()
        .migrate();
  }

  private DataSource dataSource() {
    DriverManagerDataSource source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(
        "jdbc:postgresql://"
            + postgres.getHost()
            + ":"
            + postgres.getMappedPort(5432)
            + "/"
            + DATABASE);
    source.setUsername(postgres.getUsername());
    source.setPassword(postgres.getPassword());
    return source;
  }
}
