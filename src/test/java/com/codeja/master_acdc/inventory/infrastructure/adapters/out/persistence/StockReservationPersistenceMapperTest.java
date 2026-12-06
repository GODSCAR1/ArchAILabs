package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.ReservationState;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.model.StockReservationOutcome;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StockReservationPersistenceMapperTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID A = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID B = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final List<StockLine> LINES = List.of(new StockLine(A, 3), new StockLine(B, 2));

  @Test
  @DisplayName("La fila de una reserva activa vuelve al dominio completa")
  void should_restore_active_reservation_when_row_has_lines_and_result() {
    StockReservation reservation =
        StockReservationPersistenceMapper.toDomain(
            new StockReservationPersistenceMapper.Row(
                SAGA,
                ORDER,
                "ACTIVE",
                StockReservationPersistenceMapper.linesJson(
                    StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED)),
                "RESERVED",
                false));

    assertThat(reservation.sagaId()).isEqualTo(SAGA);
    assertThat(reservation.orderId()).isEqualTo(ORDER);
    assertThat(reservation.state()).isEqualTo(ReservationState.ACTIVE);
    assertThat(reservation.lines()).contains(List.of(new StockLine(A, 3), new StockLine(B, 2)));
    assertThat(reservation.reserveResult()).contains(StockReservationOutcome.RESERVED);
    assertThat(reservation.cancelledBeforeCreation()).isFalse();
  }

  @Test
  @DisplayName("La marca anticipada conserva líneas nulas y su resultado nulo")
  void should_restore_early_mark_when_lines_and_result_are_null() {
    StockReservation reservation =
        StockReservationPersistenceMapper.toDomain(
            new StockReservationPersistenceMapper.Row(SAGA, ORDER, "RELEASED", null, null, true));

    assertThat(reservation.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(reservation.lines()).isEmpty();
    assertThat(reservation.reserveResult()).isEmpty();
    assertThat(reservation.cancelledBeforeCreation()).isTrue();
  }

  @Test
  @DisplayName("Las líneas se serializan y se vuelven a leer sin perder datos")
  void should_round_trip_lines_when_reservation_is_persisted() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);

    String json = StockReservationPersistenceMapper.linesJson(reservation);

    assertThat(json).contains(A.toString(), B.toString(), "\"quantity\":3", "\"quantity\":2");
    StockReservation restored =
        StockReservationPersistenceMapper.toDomain(
            new StockReservationPersistenceMapper.Row(
                SAGA, ORDER, "ACTIVE", json, "RESERVED", false));
    assertThat(restored.lines()).contains(LINES);
  }

  @Test
  @DisplayName("Una línea serializada inválida no se restaura")
  void should_reject_line_when_quantity_is_not_positive() {
    String json =
        """
        [{"productId":"%s","quantity":0}]
        """
            .formatted(A);

    assertThatThrownBy(
            () ->
                StockReservationPersistenceMapper.toDomain(
                    new StockReservationPersistenceMapper.Row(
                        SAGA, ORDER, "ACTIVE", json, "RESERVED", false)))
        .isInstanceOf(InvalidStockException.class);
  }

  @Test
  @DisplayName("Un resultado desconocido no se restaura")
  void should_reject_row_when_result_is_unknown() {
    assertThatThrownBy(
            () ->
                StockReservationPersistenceMapper.toDomain(
                    new StockReservationPersistenceMapper.Row(
                        SAGA, ORDER, "REJECTED", "[]", "OTHER", false)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
