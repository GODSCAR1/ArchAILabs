package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryStockKafkaRelay;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

class InventoryCheckoutStockEventsIT extends IntegrationTest {
  private static final String TOPIC = "inventory.stock-levels";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired private ReserveCheckoutStockUseCase reserve;
  @Autowired private ReleaseCheckoutStockUseCase release;
  @Autowired private InventoryStockKafkaRelay stockRelay;
  @Autowired private KafkaContainer kafka;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Checkout conserva publicación de saldo por producto")
  void should_publish_absolute_balance_for_each_product_when_checkout_reserves_and_releases() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    insert(first, 10);
    insert(second, 5);
    UUID sagaId = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();

    reserve.reserve(new ReserveCheckoutStockCommand(sagaId, orderId, lines(first, 3, second, 2)));
    release.release(new ReleaseCheckoutStockCommand(sagaId, orderId));
    assertThat(pendingStockEvents()).isEqualTo(4);

    stockRelay.publishPending();
    assertThat(pendingStockEvents()).isEqualTo(2);
    stockRelay.publishPending();
    assertThat(pendingStockEvents()).isZero();

    assertBalances(first, 7, 10);
    assertBalances(second, 3, 5);
  }

  @Test
  @DisplayName("Rechazos, duplicados y marcas no crean eventos de saldo")
  void should_not_publish_extra_stock_when_checkout_does_not_change_balance() {
    UUID product = UUID.randomUUID();
    insert(product, 1);
    UUID rejected = UUID.randomUUID();
    UUID orderId = UUID.randomUUID();
    reserve.reserve(new ReserveCheckoutStockCommand(rejected, orderId, lines(product, 3)));
    reserve.reserve(new ReserveCheckoutStockCommand(rejected, orderId, lines(product, 3)));
    release.release(new ReleaseCheckoutStockCommand(UUID.randomUUID(), UUID.randomUUID()));

    stockRelay.publishPending();

    assertThat(pendingStockEvents()).isZero();
    assertThat(
            jdbc.queryForObject(
                "select available from stock where product_id = ?", Integer.class, product))
        .isEqualTo(1);
  }

  private void assertBalances(UUID productId, int... expected) {
    List<String> messages =
        new InventoryCheckoutKafka(kafka.getBootstrapServers())
            .values(TOPIC, productId.toString(), expected.length);
    assertThat(messages)
        .extracting(message -> JSON.readTree(message).path("payload").path("available").asInt())
        .containsExactly(Arrays.stream(expected).boxed().toArray(Integer[]::new));
    assertThat(messages)
        .extracting(message -> JSON.readTree(message).path("stockVersion").asLong())
        .containsExactly(2L, 3L);
  }

  private void insert(UUID productId, int available) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, 1)",
        productId,
        available);
  }

  private int pendingStockEvents() {
    return jdbc.queryForObject(
        "select count(*) from inventory_stock_outbox where published_at is null", Integer.class);
  }

  private static List<StockLine> lines(
      UUID first, int firstQuantity, UUID second, int secondQuantity) {
    return List.of(new StockLine(first, firstQuantity), new StockLine(second, secondQuantity));
  }

  private static List<StockLine> lines(UUID productId, int quantity) {
    return List.of(new StockLine(productId, quantity));
  }
}
