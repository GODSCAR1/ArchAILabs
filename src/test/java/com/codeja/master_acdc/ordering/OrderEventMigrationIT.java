package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.OrderBearer;
import com.codeja.master_acdc.identity.domain.port.AccessTokenIssuer;
import java.io.IOException;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;

class OrderEventMigrationIT extends IntegrationTest {
  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate admin;
  @Autowired private MockMvc mvc;
  @Autowired private AccessTokenIssuer issuer;
  private JdbcTemplate jdbc;
  private boolean databaseCreated;
  private boolean legacySchemaCreated;

  @BeforeEach
  void create_database() {
    admin.execute("CREATE DATABASE order_event_migration");
    databaseCreated = true;
    jdbc = new JdbcTemplate(dataSource());
    migrate("11");
  }

  @AfterEach
  void drop_database() {
    if (legacySchemaCreated) {
      admin.execute("DROP SCHEMA order_event_legacy CASCADE");
    }
    if (databaseCreated) {
      admin.execute("DROP DATABASE order_event_migration WITH (FORCE)");
    }
  }

  @Test
  @DisplayName("Pedido anterior continúa desde versión uno")
  void should_continue_from_one_when_migrated_order_is_cancelled_over_http() throws Exception {
    legacySchemaCreated = true;
    migrateLegacySchema("11");
    UUID id = UUID.randomUUID();
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    String bearer = OrderBearer.issue(admin, issuer, customer, "CUSTOMER");
    seedLegacyOrder(id, customer, product);
    migrateLegacySchema("12");
    assertLegacyState(id, "PENDING", 1);
    assertThat(
            admin.queryForObject(
                """
                select count(*) from order_event_legacy.outbox_event
                """,
                Integer.class))
        .isZero();
    migrateLegacySchema("16");
    useLegacySchemaInsideCancellation(id, customer);
    mvc.perform(
            post("/api/orders/{id}/cancellation", id).header("Authorization", "Bearer " + bearer))
        .andExpect(status().isOk());
    assertLegacyState(id, "CANCELLED", 2);
    assertThat(
            admin.queryForList(
                """
                select aggregate_version from order_event_legacy.outbox_event where aggregate_id = ?
                """,
                Integer.class,
                id))
        .containsExactly(1, 2);
    assertThat(
            admin.queryForObject(
                """
                select available from order_event_legacy.stock where product_id = ?
                """,
                Integer.class,
                product))
        .isEqualTo(10);
  }

  private void assertLegacyState(UUID id, String state, int version) {
    assertThat(
            admin.queryForMap(
                """
                select status, version from order_event_legacy.orders where id = ?
                """,
                id))
        .containsEntry("status", state)
        .containsEntry("version", version);
  }

  private void seedLegacyOrder(UUID id, UUID customer, UUID product) {
    admin.update(
        """
        insert into order_event_legacy.orders (id, customer_id, status) values (?, ?, 'PENDING')
        """,
        id,
        customer);
    admin.update(
        """
        insert into order_event_legacy.order_lines (order_id, product_id, quantity) values (?, ?, 3)
        """,
        id,
        product);
    admin.update(
        """
        insert into order_event_legacy.stock (product_id, available) values (?, 7)
        """,
        product);
  }

  private void useLegacySchemaInsideCancellation(UUID id, UUID customer) {
    // SET LOCAL alcanza JPA, historial y liberación sin cambiar el contexto compartido ni sus
    // beans.
    doAnswer(
            call -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
              admin.execute("SET LOCAL search_path TO order_event_legacy, public");
              return call.callRealMethod();
            })
        .when(spiedOrders)
        .findByIdAndCustomerId(id, customer);
  }

  private void migrateLegacySchema(String target) {
    Flyway.configure()
        .dataSource(admin.getDataSource())
        .schemas("order_event_legacy")
        .defaultSchema("order_event_legacy")
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion(target))
        .load()
        .migrate();
  }

  @Test
  @DisplayName("Migración marca las filas existentes como publicadas sin reenviarlas")
  void should_mark_existing_rows_published_when_migrating_to_event_publication_version() {
    var before = migrateHistoricalRowsToFourteen();

    migrate("15");

    assertThat(jdbc.queryForList("select id, payload::text from outbox_event order by id"))
        .containsExactlyElementsOf(before);
    assertThat(
            jdbc.queryForList(
                "select event_id, message, published_at from outbox_event order by id"))
        .allSatisfy(
            row -> {
              assertThat(row.get("event_id")).isNotNull();
              assertThat(row.get("message")).isNull();
              assertThat(row.get("published_at")).isNotNull();
            });
    assertPublicationColumns();
  }

  private java.util.List<java.util.Map<String, Object>> migrateHistoricalRowsToFourteen() {
    UUID customer = UUID.randomUUID();
    UUID withEvent = UUID.randomUUID();
    UUID withoutEvent = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    jdbc.update(
        "insert into customers (id, name, first_name) values (?, ?, ?)", customer, "Ana", "Ana");
    seedOrder(withEvent, customer, product);
    seedOrder(withoutEvent, customer, product);
    migrate("12");
    jdbc.update(
        """
        insert into outbox_event
        (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 2, 'order.cancelled.v1', cast(? as jsonb), now())
        """,
        withEvent,
        """
        {"type":"order.cancelled.v1","orderId":"%s","aggregateVersion":2,"occurredAt":"2026-12-01T10:00:00Z"}
        """
            .formatted(withEvent));
    migrate("14");
    var before = jdbc.queryForList("select id, payload::text from outbox_event order by id");
    assertThat(before).hasSize(3);
    return before;
  }

  private void seedOrder(UUID id, UUID customer, UUID product) {
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, 'PENDING')", id, customer);
    jdbc.update(
        "insert into order_lines (order_id, product_id, quantity) values (?, ?, 2)", id, product);
  }

  private void assertPublicationColumns() {
    assertThat(
            jdbc.queryForList(
                """
                select column_name || ':' || data_type || ':' || is_nullable
                from information_schema.columns where table_name = 'outbox_event'
                order by ordinal_position
                """,
                String.class))
        .containsExactly(
            "id:bigint:NO",
            "aggregate_id:uuid:NO",
            "aggregate_version:integer:NO",
            "event_type:character varying:NO",
            "payload:jsonb:NO",
            "occurred_at:timestamp with time zone:NO",
            "created_at:timestamp with time zone:NO",
            "event_id:uuid:NO",
            "message:jsonb:YES",
            "published_at:timestamp with time zone:YES");
  }

  @Test
  void should_preserve_orders_and_create_empty_outbox_when_migrating() throws IOException {
    UUID customer = UUID.randomUUID();
    UUID product = UUID.randomUUID();
    jdbc.update(
        "insert into customers (id, name, first_name) values (?, ?, ?)", customer, "Ana", "Ana");
    for (String state : List.of("PENDING", "PAID", "CANCELLED", "REFUNDED")) {
      UUID id = UUID.randomUUID();
      jdbc.update(
          "insert into orders (id, customer_id, status) values (?, ?, ?)", id, customer, state);
      jdbc.update(
          "insert into order_lines (order_id, product_id, quantity) values (?, ?, ?)",
          id,
          product,
          3);
    }
    migrate("12");
    assertThat(jdbc.queryForList("select status from orders", String.class))
        .containsExactlyInAnyOrder("PENDING", "PAID", "CANCELLED", "REFUNDED");
    assertThat(jdbc.queryForObject("select count(*) from orders where version = 1", Integer.class))
        .isEqualTo(4);
    assertThat(jdbc.queryForObject("select sum(quantity) from order_lines", Integer.class))
        .isEqualTo(12);
    assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class)).isZero();
    UUID newOrder = UUID.randomUUID();
    jdbc.update(
        "insert into orders (id, customer_id, status) values (?, ?, ?)",
        newOrder,
        customer,
        "PENDING");
    assertThat(
            jdbc.queryForObject("select version from orders where id = ?", Integer.class, newOrder))
        .isEqualTo(1);
    assertSchema();
    for (String name : List.of("order_version_positive", "order_event_payload_consistent")) {
      String sql =
          new ClassPathResource("db/checks/" + name + ".sql")
              .getContentAsString(StandardCharsets.UTF_8);
      assertThat(jdbc.queryForList(sql)).isEmpty();
    }
  }

  private void assertSchema() {
    assertOutboxColumns();
    assertThat(
            jdbc.queryForMap(
                """
                select data_type, is_nullable, column_default from information_schema.columns
                where table_name = 'orders' and column_name = 'version'
                """))
        .containsEntry("data_type", "integer")
        .containsEntry("is_nullable", "NO")
        .containsEntry("column_default", "1");
    assertThat(
            jdbc.queryForObject(
                """
                select count(*) from pg_indexes where tablename = 'outbox_event'
                and indexdef like '%(id)%'
                """,
                Integer.class))
        .isEqualTo(1);
  }

  private void assertOutboxColumns() {
    assertThat(
            jdbc.queryForList(
                """
                select column_name || ':' || data_type || ':' || is_nullable
                from information_schema.columns where table_name = 'outbox_event'
                order by ordinal_position
                """,
                String.class))
        .containsExactly(
            "id:bigint:NO",
            "aggregate_id:uuid:NO",
            "aggregate_version:integer:NO",
            "event_type:character varying:NO",
            "payload:jsonb:NO",
            "occurred_at:timestamp with time zone:NO",
            "created_at:timestamp with time zone:NO");
  }

  private DataSource dataSource() {
    DriverManagerDataSource source = new DriverManagerDataSource();
    source.setDriverClassName("org.postgresql.Driver");
    source.setUrl(
        "jdbc:postgresql://"
            + postgres.getHost()
            + ":"
            + postgres.getMappedPort(5432)
            + "/order_event_migration");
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
