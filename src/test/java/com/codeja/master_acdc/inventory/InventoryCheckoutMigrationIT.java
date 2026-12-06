package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

class InventoryCheckoutMigrationIT extends IntegrationTest {
  private static final String DATABASE = "inventory_checkout_migration";
  private static final String CHECKS = "db/checks/";
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID A = UUID.fromString("33333333-3333-3333-3333-333333333333");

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
  @DisplayName("V18 añade las tablas sin tocar los datos anteriores")
  void should_add_tables_and_keep_previous_data_when_migrating_from_v17() {
    migrate("17");
    UUID productId = UUID.randomUUID();
    jdbc.update("insert into stock (product_id, available) values (?, 9)", productId);

    migrate("18");

    assertThat(tableExists("stock_reservation")).isTrue();
    assertThat(tableExists("inventory_checkout_outbox")).isTrue();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, productId))
        .isEqualTo(9);
    assertChecksPass();
  }

  @Test
  @DisplayName("Una base nueva migra hasta V18 con las tablas vacías")
  void should_create_empty_tables_when_migrating_from_zero() {
    migrate("18");

    assertThat(jdbc.queryForObject("select count(*) from stock_reservation", Integer.class))
        .isZero();
    assertThat(jdbc.queryForObject("select count(*) from inventory_checkout_outbox", Integer.class))
        .isZero();
    assertChecksPass();
  }

  @Test
  @DisplayName("Las combinaciones inválidas de la reserva se rechazan")
  void should_reject_invalid_reservation_when_constraints_are_checked() {
    migrate("18");

    assertThatThrownBy(() -> insertReservation("ACTIVE", null, null, false))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertReservation("REJECTED", "[]", null, false))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertReservation("RELEASED", "[]", "RESERVED", true))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertReservation("RELEASED", "[]", null, false))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThatThrownBy(() -> insertReservation("UNKNOWN", "[]", null, false))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  @DisplayName("Las invariantes detectan reservas y respuestas incoherentes")
  void should_report_incoherent_rows_when_checks_run() {
    migrate("18");
    insertReservation(
        "REJECTED",
        "[{\"productId\":\"%s\",\"quantity\":1}]".formatted(A),
        "UNKNOWN_PRODUCT",
        false);
    jdbc.update(
        """
        update stock_reservation set lines = cast(? as jsonb) where saga_id = ?
        """,
        """
        [{"productId":"%s","quantity":1},{"productId":"%s","quantity":2}]
        """
            .formatted(A, A),
        SAGA);

    assertThat(checkRows("stock_reservation_consistent")).hasSize(1);

    jdbc.update("delete from stock_reservation");
    insertReply(UUID.randomUUID(), "StockReserved");
    UUID eventId =
        jdbc.queryForObject("select event_id from inventory_checkout_outbox", UUID.class);
    jdbc.update(
        """
        update inventory_checkout_outbox set message =
            jsonb_set(message, '{sagaId}', to_jsonb(?::text))
        where event_id = ?
        """,
        UUID.randomUUID().toString(),
        eventId);

    assertThat(checkRows("inventory_checkout_outbox_consistent")).hasSize(1);
  }

  @Test
  @DisplayName("Las filas válidas de una reserva y su respuesta pasan las invariantes")
  void should_accept_valid_rows_when_checks_run() {
    migrate("18");
    insertReservation(
        "ACTIVE",
        """
        [{"productId":"%s","quantity":2}]
        """
            .formatted(A),
        "RESERVED",
        false);
    insertReply(SAGA, "StockReserved");

    assertChecksPass();
  }

  private void insertReservation(String state, String lines, String result, boolean cancelled) {
    jdbc.update(
        """
        insert into stock_reservation
        (saga_id, order_id, state, lines, reserve_result, cancelled_before_creation)
        values (?, ?, ?, cast(? as jsonb), ?, ?)
        """,
        SAGA,
        ORDER,
        state,
        lines,
        result,
        cancelled);
  }

  private void insertReply(UUID sagaId, String type) {
    UUID eventId = UUID.randomUUID();
    String reason = "StockRejected".equals(type) ? ",\"reason\":\"INSUFFICIENT_STOCK\"" : "";
    jdbc.update(
        """
        insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message)
        values (?, ?, '2026-12-03T10:15:30Z'::timestamptz, cast(? as jsonb))
        """,
        sagaId,
        eventId,
        """
        {"eventId":"%s","type":"%s","version":1,"occurredAt":"2026-12-03T10:15:30Z",
         "sagaId":"%s","payload":{%s}}
        """
            .formatted(eventId, type, sagaId, reason));
  }

  private void assertChecksPass() {
    assertThat(checkRows("stock_reservation_consistent")).isEmpty();
    assertThat(checkRows("inventory_checkout_outbox_consistent")).isEmpty();
  }

  private List<Object> checkRows(String check) {
    String sql = readCheck(check);
    return jdbc.queryForList(sql).stream().map(row -> row.values().iterator().next()).toList();
  }

  private static String readCheck(String check) {
    try {
      return new ClassPathResource(CHECKS + check + ".sql")
          .getContentAsString(StandardCharsets.UTF_8);
    } catch (java.io.IOException exception) {
      throw new IllegalStateException("could not read check " + check, exception);
    }
  }

  private boolean tableExists(String table) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select exists (select 1 from information_schema.tables
                           where table_schema = 'public' and table_name = ?)
            """,
            Boolean.class,
            table));
  }

  private void migrate(String target) {
    Flyway.configure()
        .dataSource(jdbc.getDataSource())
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
