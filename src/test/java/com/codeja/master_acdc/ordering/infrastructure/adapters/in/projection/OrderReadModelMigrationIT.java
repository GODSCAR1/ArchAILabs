package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.application.port.ProjectDailySales;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderDetail;
import com.codeja.master_acdc.ordering.application.port.ProjectOrderSummary;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OrderReadModelMigrationIT extends IntegrationTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  @Autowired private PostgreSQLContainer<?> postgres;
  @Autowired private JdbcTemplate admin;
  @Autowired private ProjectOrderSummary summaries;
  @Autowired private ProjectOrderDetail details;
  @Autowired private ProjectDailySales dailySales;
  @Autowired private MongoTemplate mongo;
  private JdbcTemplate jdbc;
  private final UUID customer = UUID.randomUUID();
  private final UUID product = UUID.randomUUID();

  @BeforeEach
  void prepare_database() {
    admin.execute("CREATE DATABASE order_read_model_migration");
    var source = new DriverManagerDataSource();
    source.setUrl(
        postgres.getJdbcUrl().replace(postgres.getDatabaseName(), "order_read_model_migration"));
    source.setUsername(postgres.getUsername());
    source.setPassword(postgres.getPassword());
    jdbc = new JdbcTemplate(source);
    migrate("11");
    jdbc.update(
        """
        insert into customers (id, name, first_name) values (?, 'Ana', 'Ana')
        """,
        customer);
    jdbc.update(
        """
        insert into stock (product_id, available) values (?, 7)
        """,
        product);
  }

  @AfterEach
  void drop_database() {
    admin.execute("DROP DATABASE order_read_model_migration WITH (FORCE)");
  }

  @Test
  @DisplayName("Importación de pedidos previos en varios estados")
  void should_import_original_values_when_legacy_orders_have_no_history() throws IOException {
    for (String state : List.of("PENDING", "PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED")) {
      seedOrder(state, customer, true);
    }
    var orders =
        jdbc.queryForList(
            """
            select id, customer_id, status, payment_amount, payment_attempt from orders order by id
            """);
    var lines = jdbc.queryForList("select * from order_lines order by order_id");
    migrate("12");
    migrate("13");
    var payloads = payloads();
    assertThat(payloads).hasSize(6);
    assertThat(payloads.stream().map(p -> p.path("status").asText()))
        .containsExactlyInAnyOrder("PENDING", "PAYING", "PAID", "SHIPPED", "CANCELLED", "REFUNDED");
    payloads.forEach(
        payload -> {
          assertThat(payload.path("aggregateVersion").asInt()).isEqualTo(1);
          assertThat(payload.path("customerName").asText()).isEqualTo("Ana");
          assertThat(payload.path("placedAt").isNull()).isTrue();
          assertThat(payload.path("lines").size()).isEqualTo(1);
          assertThat(payload.path("lines").get(0).path("quantity").asInt()).isEqualTo(3);
          assertThat(payload.path("lines").get(0).path("productName").isNull()).isTrue();
        });
    assertThat(
            jdbc.queryForList(
                """
                select id, customer_id, status, payment_amount, payment_attempt from orders order by id
                """))
        .isEqualTo(orders);
    assertThat(jdbc.queryForList("select * from order_lines order by order_id")).isEqualTo(lines);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
    assertChecks();
    replayImportedSnapshots();
    payloads.forEach(this::assertImportedViews);
    migrate("13");
    assertThat(payloads()).isEqualTo(payloads);
  }

  @Test
  @DisplayName("Importación respeta snapshots existentes y nombres ausentes")
  void should_preserve_existing_snapshots_when_importing_missing_names_and_empty_lines()
      throws IOException {
    UUID placed = seedOrder("PENDING", customer, true);
    UUID imported = seedOrder("PAID", customer, true);
    UUID missingCustomer = seedOrder("PENDING", UUID.randomUUID(), false);
    migrate("12");
    seedSnapshot(placed, "order.placed.v1");
    seedSnapshot(imported, "order.imported.v1");
    migrate("13");
    assertThat(jdbc.queryForObject("select count(*) from outbox_event", Integer.class))
        .isEqualTo(3);
    var payload =
        payloads().stream()
            .filter(p -> missingCustomer.toString().equals(p.path("orderId").asText()))
            .findFirst()
            .orElseThrow();
    assertThat(payload.path("customerName").isNull()).isTrue();
    assertThat(payload.path("lines").isEmpty()).isTrue();
    assertThat(jdbc.queryForObject("select count(*) from orders", Integer.class)).isEqualTo(3);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
    assertChecks();
    replayImportedSnapshots();
    assertThat(mongo.findById(missingCustomer, Document.class, "order_details"))
        .containsEntry("snapshotComplete", true)
        .containsEntry("customerName", null);
  }

  @Test
  @DisplayName("Pedido antiguo cancelado conserva su transición tras importar")
  void should_keep_cancellation_when_imported_snapshot_arrives_after_version_two() {
    UUID id = seedOrder("PENDING", customer, true);
    migrate("12");
    jdbc.update("update orders set status = 'CANCELLED', version = 2 where id = ?", id);
    jdbc.update(
        """
        insert into outbox_event (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 2, 'order.cancelled.v1', jsonb_build_object('type', 'order.cancelled.v1',
        'orderId', ?::text, 'aggregateVersion', 2, 'occurredAt', now(),
        'fromStatus', 'PENDING', 'toStatus', 'CANCELLED'), now())
        """,
        id,
        id);
    migrate("13");
    assertThat(payloads())
        .singleElement()
        .satisfies(
            payload -> {
              assertThat(payload.path("aggregateVersion").asInt()).isEqualTo(1);
              assertThat(payload.path("status").asText()).isEqualTo("PENDING");
            });
    replayImportedSnapshots();
    for (String collection : List.of("order_summaries", "order_details")) {
      assertThat(mongo.findById(id, Document.class, collection))
          .containsEntry("snapshotComplete", true)
          .containsEntry("status", "CANCELLED")
          .containsEntry("version", 2)
          .containsEntry("customerName", "Ana");
    }
    assertThat(
            mongo.findById(id, Document.class, "order_details").getList("history", Document.class))
        .hasSize(2);
    assertThat(jdbc.queryForMap("select status, version from orders where id = ?", id))
        .containsEntry("status", "CANCELLED")
        .containsEntry("version", 2);
    assertThat(jdbc.queryForObject("select available from stock", Integer.class)).isEqualTo(7);
  }

  private void replayImportedSnapshots() {
    for (OrderProjectionEnvelope envelope :
        jdbc.query(
            """
            select aggregate_id, aggregate_version, event_type, payload::text, occurred_at
            from outbox_event order by id
            """,
            (row, index) ->
                new OrderProjectionEnvelope(
                    row.getObject("aggregate_id", UUID.class),
                    row.getInt("aggregate_version"),
                    row.getString("event_type"),
                    row.getString("payload"),
                    row.getTimestamp("occurred_at").toInstant()))) {
      OrderProjectionEvent event = OrderProjectionPayloadMapper.fromEnvelope(envelope);
      summaries.project(event);
      details.project(event);
      dailySales.project(event);
    }
  }

  private void assertImportedViews(JsonNode payload) {
    UUID id = UUID.fromString(payload.path("orderId").asText());
    for (String collection : List.of("order_summaries", "order_details")) {
      assertThat(mongo.findById(id, Document.class, collection))
          .containsEntry("snapshotComplete", true)
          .containsEntry("version", 1)
          .containsEntry("status", payload.path("status").asText())
          .containsEntry("placedAt", null);
    }
    var document = mongo.findById(id, Document.class, "order_details");
    assertThat(document.getList("history", Document.class)).hasSize(1);
    assertThat(document.getList("lines", Document.class)).hasSize(payload.path("lines").size());
  }

  private UUID seedOrder(String state, UUID owner, boolean withLines) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        insert into orders (id, customer_id, status) values (?, ?, ?)
        """,
        id,
        owner,
        state);
    if (withLines) {
      jdbc.update(
          """
          insert into order_lines (order_id, product_id, quantity) values (?, ?, 3)
          """,
          id,
          product);
    }
    return id;
  }

  private void seedSnapshot(UUID id, String type) {
    var at = Instant.parse("2026-12-01T10:00:00Z");
    var payload =
        JSON.createObjectNode()
            .put("type", type)
            .put("orderId", id.toString())
            .put("aggregateVersion", 1)
            .put("occurredAt", at.toString())
            .put("customerId", customer.toString())
            .put("customerName", "Ana")
            .put("status", "PAID");
    if ("order.placed.v1".equals(type)) {
      payload.put("placedAt", at.toString());
    } else {
      payload.putNull("placedAt");
    }
    payload
        .putArray("lines")
        .addObject()
        .put("productId", product.toString())
        .put("quantity", 3)
        .putNull("productName");
    jdbc.update(
        """
        insert into outbox_event (aggregate_id, aggregate_version, event_type, payload, occurred_at)
        values (?, 1, ?, ?::jsonb, ?)
        """,
        id,
        type,
        JSON.writeValueAsString(payload),
        java.sql.Timestamp.from(at));
  }

  private List<JsonNode> payloads() {
    return jdbc
        .queryForList(
            """
            select payload::text from outbox_event where event_type = 'order.imported.v1' order by id
            """,
            String.class)
        .stream()
        .map(JSON::readTree)
        .toList();
  }

  private void assertChecks() throws IOException {
    for (String check :
        List.of(
            "order_import_snapshot_complete",
            "order_import_version_consistent",
            "order_import_not_duplicated")) {
      assertThat(
              jdbc.queryForList(
                  new ClassPathResource("db/checks/" + check + ".sql")
                      .getContentAsString(StandardCharsets.UTF_8)))
          .isEmpty();
    }
    assertThat(jdbc.queryForList("select last_event_id from projection_checkpoint", Long.class))
        .containsExactlyInAnyOrder(0L, 0L);
  }

  private void migrate(String version) {
    Flyway.configure()
        .dataSource(jdbc.getDataSource())
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion(version))
        .load()
        .migrate();
  }
}
