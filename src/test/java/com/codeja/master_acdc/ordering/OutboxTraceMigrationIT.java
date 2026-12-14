package com.codeja.master_acdc.ordering;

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

class OutboxTraceMigrationIT extends IntegrationTest {
  private static final String DATABASE = "outbox_trace_migration";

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
    migrate("22");
    UUID order = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PAID')", order, customer);
    UUID product = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, 3)", product);
    insertOldRows(order, product);

    migrate("23");

    assertThat(traceparent(order)).isNull();
    assertThat(message(order)).isNotNull();
    assertThat(column("outbox_event")).isTrue();
    assertThat(column("checkout_command_outbox")).isTrue();
    assertThat(column("inventory_stock_outbox")).isTrue();
    assertThat(column("inventory_checkout_outbox")).isTrue();
    assertThat(column("billing_checkout_outbox")).isTrue();
    insertOldRows(UUID.randomUUID(), UUID.randomUUID());
  }

  private void insertOldRows(UUID order, UUID product) {
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at, message)
        values (?, 1, 'OrderConfirmed', '{}'::jsonb, ?, '{}'::jsonb)
        """,
        order,
        Timestamp.from(Instant.now()));
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, occurred_at, message)
        values (?, 1, ?, '{}'::jsonb)
        on conflict (product_id, stock_version) do nothing
        """,
        product,
        Timestamp.from(Instant.now()));
    jdbc.update(
        """
        insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message)
        values (?, ?, ?, '{}'::jsonb)
        """,
        UUID.randomUUID(),
        UUID.randomUUID(),
        Timestamp.from(Instant.now()));
    jdbc.update(
        """
        insert into billing_checkout_outbox (saga_id, event_id, occurred_at, message)
        values (?, ?, ?, '{}'::jsonb)
        """,
        UUID.randomUUID(),
        UUID.randomUUID(),
        Timestamp.from(Instant.now()));
  }

  private boolean column(String table) {
    return jdbc.queryForObject(
            """
            select count(*) from information_schema.columns
            where table_schema = 'public' and table_name = ? and column_name = 'traceparent'
            """,
            Integer.class,
            table)
        == 1;
  }

  private String traceparent(UUID order) {
    return jdbc.queryForObject(
        "select traceparent from outbox_event where aggregate_id = ?", String.class, order);
  }

  private String message(UUID order) {
    return jdbc.queryForObject(
        "select message::text from outbox_event where aggregate_id = ?", String.class, order);
  }

  private void migrate(String target) {
    Flyway.configure()
        .dataSource(dataSource())
        .locations("classpath:db/migration")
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
