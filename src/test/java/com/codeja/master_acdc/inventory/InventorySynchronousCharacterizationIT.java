package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.api.InventoryFacade;
import com.codeja.master_acdc.inventory.domain.model.ReservationResult;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

class InventorySynchronousCharacterizationIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID UNKNOWN = UUID.fromString("33333333-3333-3333-3333-333333333333");

  @Autowired private InventoryFacade inventory;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("La API síncrona conserva el resultado completo de reservar y liberar")
  void should_keep_complete_result_when_synchronous_reservation_is_released() {
    insert(A, 10, 4);
    insert(B, 5, 2);

    ReservationResult result = inventory.reserve(List.of(new StockLine(A, 3), new StockLine(B, 2)));

    assertThat(result).isEqualTo(ReservationResult.RESERVED);
    assertThat(stockSnapshot())
        .containsExactly(
            Map.of("product_id", A, "available", 7, "stock_version", 5L),
            Map.of("product_id", B, "available", 3, "stock_version", 3L));
    assertThat(outboxSnapshot())
        .extracting(row -> row.get("product_id"))
        .containsExactlyInAnyOrder(A, B);

    inventory.release(List.of(new StockLine(A, 3), new StockLine(B, 2)));

    assertThat(stockSnapshot())
        .containsExactly(
            Map.of("product_id", A, "available", 10, "stock_version", 6L),
            Map.of("product_id", B, "available", 5, "stock_version", 4L));
    assertThat(outboxCount()).isEqualTo(4);
  }

  @Test
  @DisplayName("Un producto desconocido no deja efectos y conserva su resultado")
  void should_keep_unknown_result_when_synchronous_reservation_has_unknown_product() {
    insert(A, 10, 1);

    ReservationResult result =
        inventory.reserve(List.of(new StockLine(A, 3), new StockLine(UNKNOWN, 1)));

    assertThat(result).isEqualTo(ReservationResult.UNKNOWN_PRODUCT);
    assertThat(stockSnapshot())
        .containsExactly(Map.of("product_id", A, "available", 10, "stock_version", 1L));
    assertThat(outboxCount()).isZero();
  }

  @Test
  @DisplayName("Una insuficiencia posterior revierte la línea ya descontada")
  void should_rollback_first_line_when_synchronous_reservation_is_insufficient() {
    insert(A, 10, 1);
    insert(B, 1, 1);

    ReservationResult result = inventory.reserve(List.of(new StockLine(A, 3), new StockLine(B, 2)));

    assertThat(result).isEqualTo(ReservationResult.INSUFFICIENT_STOCK);
    assertThat(stockSnapshot())
        .containsExactly(
            Map.of("product_id", A, "available", 10, "stock_version", 1L),
            Map.of("product_id", B, "available", 1, "stock_version", 1L));
    assertThat(outboxCount()).isZero();
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private List<Map<String, Object>> stockSnapshot() {
    return jdbc.queryForList(
        "select product_id, available, stock_version from stock order by product_id");
  }

  private List<Map<String, Object>> outboxSnapshot() {
    return jdbc.queryForList(
        """
        select product_id, stock_version, event_id, message
        from inventory_stock_outbox order by product_id, stock_version
        """);
  }

  private int outboxCount() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }
}
