package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

class StockEventAtomicityIT extends IntegrationTest {
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  @Autowired private InventoryFacade inventory;
  @Autowired private JdbcTemplate jdbc;

  @Test
  @DisplayName("Fallo al registrar el evento revierte la reserva")
  void should_rollback_reservation_when_event_record_fails() {
    insert(A, 10, 4);
    failOutbox("fail_reservation_event");

    try {
      assertThatThrownBy(() -> inventory.reserve(List.of(new StockLine(A, 3))))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertStock(A, 10, 4);
      assertThat(outboxCount()).isZero();
    } finally {
      dropFailure("fail_reservation_event");
    }
  }

  @Test
  @DisplayName("Fallo al registrar el evento revierte la liberación")
  void should_rollback_release_when_event_record_fails() {
    insert(A, 7, 5);
    failOutbox("fail_release_event");

    try {
      assertThatThrownBy(() -> inventory.release(List.of(new StockLine(A, 3))))
          .isInstanceOf(DataIntegrityViolationException.class);
      assertStock(A, 7, 5);
      assertThat(outboxCount()).isZero();
    } finally {
      dropFailure("fail_release_event");
    }
  }

  @Test
  @DisplayName("Reserva de varias líneas fallida no deja eventos")
  void should_not_leave_events_when_multiline_reservation_fails() {
    insert(A, 10, 1);
    insert(B, 1, 1);

    ReservationResult result = inventory.reserve(List.of(new StockLine(A, 3), new StockLine(B, 2)));

    assertThat(result).isEqualTo(ReservationResult.INSUFFICIENT_STOCK);
    assertStock(A, 10, 1);
    assertStock(B, 1, 1);
    assertThat(outboxCount()).isZero();
  }

  private void failOutbox(String constraint) {
    jdbc.execute(
        "alter table inventory_stock_outbox add constraint "
            + constraint
            + " check (false) not valid");
  }

  private void dropFailure(String constraint) {
    jdbc.execute("alter table inventory_stock_outbox drop constraint if exists " + constraint);
  }

  private void insert(UUID productId, int available, long version) {
    jdbc.update(
        "insert into stock (product_id, available, stock_version) values (?, ?, ?)",
        productId,
        available,
        version);
  }

  private void assertStock(UUID productId, int available, long version) {
    Map<String, Object> row =
        jdbc.queryForMap(
            "select available, stock_version from stock where product_id = ?", productId);
    assertThat(row).containsEntry("available", available).containsEntry("stock_version", version);
  }

  private int outboxCount() {
    return jdbc.queryForObject("select count(*) from inventory_stock_outbox", Integer.class);
  }
}
