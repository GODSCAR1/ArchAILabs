package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockRepositoryAdapter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class InventoryStockOutboxIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Autowired private InventoryFacade inventory;
  @Autowired private StockRepositoryAdapter adapter;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactions;

  @Test
  @DisplayName("Reserva de pedido registra saldo y versión")
  void should_record_stock_and_version_when_order_reservation_is_applied() {
    insert(A, 10, 4);

    inventory.reserve(List.of(new StockLine(A, 3)));

    assertStock(A, 7, 5);
    assertEvent(A, 7, 5);
  }

  @Test
  @DisplayName("Reserva directa registra saldo y versión")
  void should_record_stock_and_version_when_direct_reservation_is_applied() {
    insert(A, 10, 4);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> adapter.save(new StockBalance(A, 7)));

    assertStock(A, 7, 5);
    assertEvent(A, 7, 5);
  }

  @Test
  @DisplayName("Liberación registra saldo y versión")
  void should_record_stock_and_version_when_release_is_applied() {
    insert(A, 7, 5);

    inventory.release(List.of(new StockLine(A, 3)));

    assertStock(A, 10, 6);
    assertEvent(A, 10, 6);
  }

  @Test
  @DisplayName("Ajuste autorizado registra saldo y versión")
  void should_record_stock_and_version_when_authorized_adjustment_is_applied() {
    insert(A, 0, 6);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> adapter.save(new StockBalance(A, 12)));

    assertStock(A, 12, 7);
    assertEvent(A, 12, 7);
  }

  @Test
  @DisplayName("Escritura sin cambio no inventa versión")
  void should_not_invent_version_when_stock_does_not_change() {
    insert(A, 10, 4);
    insertOutbox(A, 10, 4);

    new TransactionTemplate(transactions)
        .executeWithoutResult(status -> adapter.save(new StockBalance(A, 10)));

    assertStock(A, 10, 4);
    assertThat(outboxCount(A)).isEqualTo(1);
    assertEvent(A, 10, 4);
  }

  @Test
  void should_record_event_per_line_when_reservation_has_several_products() {
    insert(A, 10, 1);
    insert(B, 20, 1);

    inventory.reserve(List.of(new StockLine(A, 3), new StockLine(B, 5)));

    assertStock(A, 7, 2);
    assertStock(B, 15, 2);
    assertEvent(A, 7, 2);
    assertEvent(B, 15, 2);
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private void insertOutbox(UUID productId, int available, long version) {
    UUID eventId = UUID.randomUUID();
    String message =
        """
        {"eventId":"%s","type":"StockLevelChanged","version":1,
         "occurredAt":"2026-12-03T10:15:30Z","productId":"%s","stockVersion":%d,
         "payload":{"available":%d}}
        """
            .formatted(eventId, productId, version, available);
    jdbc.update(
        """
        insert into inventory_stock_outbox
        (product_id, stock_version, event_id, occurred_at, message)
        values (?, ?, ?, now(), cast(? as jsonb))
        """,
        productId,
        version,
        eventId,
        message);
  }

  private void assertStock(UUID productId, int available, long version) {
    Map<String, Object> row =
        jdbc.queryForMap(
            "select available, stock_version from stock where product_id = ?", productId);
    assertThat(row).containsEntry("available", available).containsEntry("stock_version", version);
  }

  private void assertEvent(UUID productId, int available, long version) {
    Map<String, Object> row =
        jdbc.queryForMap(
            """
            select stock_version, message::text as message from inventory_stock_outbox
            where product_id = ? order by stock_version desc limit 1
            """,
            productId);
    assertThat(row.get("stock_version")).isEqualTo(version);
    tools.jackson.databind.JsonNode message =
        tools.jackson.databind.json.JsonMapper.builder()
            .build()
            .readTree((String) row.get("message"));
    assertThat(message.path("productId").asText()).isEqualTo(productId.toString());
    assertThat(message.path("stockVersion").asLong()).isEqualTo(version);
    assertThat(message.path("payload").path("available").asInt()).isEqualTo(available);
  }

  private int outboxCount(UUID productId) {
    return jdbc.queryForObject(
        "select count(*) from inventory_stock_outbox where product_id = ?",
        Integer.class,
        productId);
  }
}
