package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class InventoryCheckoutRelayIT extends IntegrationTest {
  private static final Instant AT = Instant.parse("2026-12-03T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final SchemaRegistry SCHEMAS =
      SchemaRegistry.withDefaultDialect(
          SpecificationVersion.DRAFT_2020_12,
          builder -> builder.nodeReader(reader -> reader.jsonMapper(JSON)));
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Autowired private InventoryCheckoutKafkaRelay relay;
  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private ReleaseCheckoutStockUseCase release;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private PlatformTransactionManager manager;

  @Test
  @DisplayName("Broker caído conserva la respuesta pendiente")
  void should_keep_reply_pending_when_broker_is_unavailable() {
    UUID sagaId = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    insertPending(sagaId, eventId, "StockReserved", null);

    InventoryCheckoutKafkaRelay unreachable =
        new InventoryCheckoutKafkaRelay(
            jdbc,
            new TransactionTemplate(manager),
            producerFactory("localhost:1"),
            InventoryCheckoutKafka.REPLIES,
            TraceContext.noop());
    assertThatThrownBy(unreachable::publishPending).isInstanceOf(RuntimeException.class);
    assertThat(published(sagaId)).isFalse();

    relay.publishPending();

    String message = replies(sagaId).getFirst();
    assertThat(published(sagaId)).isTrue();
    assertThat(JSON.readTree(message).path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(stockEvents()).isZero();
  }

  @Test
  @DisplayName("Relays concurrentes mantienen el orden de respuestas")
  void should_not_publish_later_reply_when_earlier_reply_is_locked() throws Exception {
    UUID sagaId = UUID.randomUUID();
    insertPending(sagaId, UUID.randomUUID(), "StockReserved", null);
    insertPending(sagaId, UUID.randomUUID(), "StockReleased", null);

    try (var connection = dataSource.getConnection()) {
      connection.setAutoCommit(false);
      try (var statement =
          connection.prepareStatement(
              """
              select id from inventory_checkout_outbox
              where saga_id = ? order by id for update
              """)) {
        statement.setObject(1, sagaId);
        boolean found = statement.executeQuery().next();
        assertThat(found).isTrue();
      }

      relay.publishPending();
      assertThat(unpublished(sagaId)).isEqualTo(2);
      connection.rollback();
    }

    relay.publishPending();
    relay.publishPending();

    List<String> messages = replies(sagaId);
    assertThat(messages).hasSize(2);
    assertThat(messages)
        .extracting(InventoryCheckoutKafka::replyType)
        .containsExactly("StockReserved", "StockReleased");
    assertThat(messages.stream().map(InventoryCheckoutKafka::replyType).distinct().count())
        .isEqualTo(2);
  }

  @Test
  @DisplayName("Las respuestas publicadas cumplen los tres esquemas v1")
  void should_publish_envelope_per_schema_when_replies_are_generated_by_the_domain() {
    Mockito.doReturn(AT).when(spiedClock).instant();
    insert(A, 10);
    UUID reserved = UUID.randomUUID();
    UUID rejected = UUID.randomUUID();
    UUID released = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(reserved, UUID.randomUUID(), lines(A, 3)));
    reserve.reserve(new ReserveCheckoutStockCommand(rejected, UUID.randomUUID(), lines(A, 20)));
    reserve.reserve(new ReserveCheckoutStockCommand(released, UUID.randomUUID(), lines(A, 1)));
    release.release(new ReleaseCheckoutStockCommand(released, orderId(released)));

    relay.publishPending();
    relay.publishPending();

    assertReply(reserved, "StockReserved", null);
    assertReply(rejected, "StockRejected", "INSUFFICIENT_STOCK");
    assertReply(released, "StockReserved", null);
    assertThat(replies(released)).hasSize(2);
    assertThat(replies(released).getLast()).contains("\"type\":\"StockReleased\"");
  }

  @Test
  @DisplayName("Republicar una respuesta conserva el mensaje y no repite stock")
  void should_keep_message_when_relay_runs_again() {
    insert(A, 10);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(A, 3)));

    relay.publishPending();
    String first = replies(sagaId).getFirst();
    relay.publishPending();

    assertThat(replies(sagaId)).containsExactly(first);
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, A))
        .isEqualTo(7);
    assertThat(jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class))
        .isEqualTo(1);
  }

  private UUID orderId(UUID sagaId) {
    return jdbc.queryForObject(
        "select order_id from stock_reservation where saga_id = ?", UUID.class, sagaId);
  }

  private void assertReply(UUID sagaId, String type, String reason) {
    String message = replies(sagaId).getFirst();
    JsonNode envelope = JSON.readTree(message);
    assertThat(envelope.path("type").asText()).isEqualTo(type);
    assertThat(envelope.path("version").asInt()).isEqualTo(1);
    assertThat(envelope.path("sagaId").asText()).isEqualTo(sagaId.toString());
    assertThat(envelope.path("occurredAt").asText()).isEqualTo(AT.toString());
    assertThat(envelope.has("orderId")).isFalse();
    if (reason == null) {
      assertThat(envelope.path("payload").size()).isZero();
    } else {
      assertThat(envelope.path("payload").path("reason").asText()).isEqualTo(reason);
    }
    assertThat(schemaErrors(envelope)).isEmpty();
  }

  private List<String> schemaErrors(JsonNode envelope) {
    String file =
        switch (envelope.path("type").asText()) {
          case "StockReserved" -> "stock-reserved.v1.schema.json";
          case "StockRejected" -> "stock-rejected.v1.schema.json";
          case "StockReleased" -> "stock-released.v1.schema.json";
          default -> throw new IllegalArgumentException("unknown reply");
        };
    return SCHEMAS
        .getSchema(JSON.readTree(Path.of("api", "events", file).toFile()))
        .validate(envelope)
        .stream()
        .map(error -> error.getInstanceLocation() + " " + error.getMessage())
        .toList();
  }

  private List<String> replies(UUID sagaId) {
    return new InventoryCheckoutKafka(kafka.getBootstrapServers())
        .values(InventoryCheckoutKafka.REPLIES, sagaId.toString(), replyCount(sagaId));
  }

  private int replyCount(UUID sagaId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_checkout_outbox where saga_id = ?", Integer.class, sagaId);
  }

  private int unpublished(UUID sagaId) {
    return jdbc.queryForObject(
        """
        select count(*) from inventory_checkout_outbox
        where saga_id = ? and published_at is null
        """,
        Integer.class,
        sagaId);
  }

  private boolean published(UUID sagaId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            select bool_and(published_at is not null)
            from inventory_checkout_outbox where saga_id = ?
            """,
            Boolean.class,
            sagaId));
  }

  private void insertPending(UUID sagaId, UUID eventId, String type, String reason) {
    String payload = reason == null ? "{}" : "{\"reason\":\"" + reason + "\"}";
    jdbc.update(
        """
        insert into inventory_checkout_outbox (saga_id, event_id, occurred_at, message)
        values (?, ?, ?, cast(? as jsonb))
        """,
        sagaId,
        eventId,
        java.sql.Timestamp.from(AT),
        """
        {"eventId":"%s","type":"%s","version":1,"occurredAt":"%s","sagaId":"%s","payload":%s}
        """
            .formatted(eventId, type, AT, sagaId, payload));
  }

  private void insert(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  private static List<StockLine> lines(UUID productId, int quantity) {
    return List.of(new StockLine(productId, quantity));
  }

  private int stockEvents() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }

  private static ProducerFactory<Object, Object> producerFactory(String bootstrap) {
    Map<String, Object> properties = new HashMap<>();
    properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
    properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    properties.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 500);
    properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 500);
    properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 1000);
    return new DefaultKafkaProducerFactory<>(properties);
  }
}
