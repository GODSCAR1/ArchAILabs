package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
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

class DailySalesCheckpointMigrationIT extends IntegrationTest {
  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate admin;
  private JdbcTemplate jdbc;
  private final UUID customer = UUID.randomUUID();
  private final UUID order = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();

  @BeforeEach
  void create_database() {
    admin.execute("DROP DATABASE IF EXISTS daily_sales_migration WITH (FORCE)");
    admin.execute("CREATE DATABASE daily_sales_migration");
    jdbc = new JdbcTemplate(dataSource());
    migrate("13");
  }

  @AfterEach
  void drop_database() {
    admin.execute("DROP DATABASE IF EXISTS daily_sales_migration WITH (FORCE)");
  }

  @Test
  @DisplayName("V14 añade solo el checkpoint daily-sales")
  void should_add_daily_sales_checkpoint_when_existing_progress_and_history_are_preserved()
      throws Exception {
    seed();
    var orders = jdbc.queryForList("select * from orders order by id");
    var events = jdbc.queryForList("select * from outbox_event order by id");
    var checkpoints =
        jdbc.queryForList("select * from projection_checkpoint order by projection_name");

    migrate("14");

    assertThat(
            jdbc.queryForMap(
                """
                select last_event_id from projection_checkpoint where projection_name = 'daily-sales'
                """))
        .containsEntry("last_event_id", 0L);
    assertThat(
            jdbc.queryForList(
                """
                select * from projection_checkpoint
                where projection_name <> 'daily-sales' order by projection_name
                """))
        .isEqualTo(checkpoints);
    assertThat(jdbc.queryForList("select * from orders order by id")).isEqualTo(orders);
    assertThat(jdbc.queryForList("select * from outbox_event order by id")).isEqualTo(events);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
    assertThat(invariantViolations()).isEmpty();
  }

  private void seed() {
    jdbc.update("insert into customers (id, name) values (?, 'Ana')", customer);
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", order, customer);
    jdbc.update("insert into stock (product_id, available) values (?, 7)", product);
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 1, 'order.placed.v1', '{"type":"order.placed.v1"}', ?)
        """,
        order,
        Timestamp.from(Instant.parse("2026-12-01T10:00:00Z")));
    jdbc.update(
        """
        update projection_checkpoint set last_event_id = 7 where projection_name = 'order-summaries'
        """);
    jdbc.update(
        """
        update projection_checkpoint set last_event_id = 5 where projection_name = 'order-details'
        """);
  }

  private java.util.List<String> invariantViolations() {
    // Invariante de la V14. Vivía en db/checks/, que solo guarda los del esquema vigente, y la
    // tabla desaparece en la V17 (contraer del lab S24).
    return jdbc.queryForList(
        """
        SELECT 'daily-sales' AS violation
        WHERE NOT EXISTS (
            SELECT 1 FROM projection_checkpoint WHERE projection_name = 'daily-sales'
        )
        UNION ALL
        SELECT projection_name FROM projection_checkpoint
        WHERE projection_name = 'daily-sales' AND last_event_id < 0
        """,
        String.class);
  }

  private DriverManagerDataSource dataSource() {
    var source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(
        "jdbc:postgresql://"
            + postgres.getHost()
            + ":"
            + postgres.getMappedPort(5432)
            + "/daily_sales_migration");
    source.setUsername(postgres.getUsername());
    source.setPassword(postgres.getPassword());
    return source;
  }

  private void migrate(String target) {
    Flyway.configure()
        .dataSource(jdbc.getDataSource())
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion(target))
        .load()
        .migrate();
  }
}
