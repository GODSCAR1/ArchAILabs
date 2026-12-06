package com.codeja.master_acdc.inventory.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.exception.StockReservationConflictException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class StockReservationTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID A = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID B = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final List<StockLine> LINES = List.of(new StockLine(A, 3), new StockLine(B, 2));

  @Test
  @DisplayName("Reserva completa queda ACTIVE y responde StockReserved")
  void should_be_active_and_reserved_when_stock_is_available() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);

    assertThat(reservation.state()).isEqualTo(ReservationState.ACTIVE);
    assertThat(reservation.reserveResult()).contains(StockReservationOutcome.RESERVED);
    assertThat(reservation.lines()).contains(List.of(new StockLine(A, 3), new StockLine(B, 2)));
    assertThat(reservation.pullEvents()).containsExactly(new StockReserved(SAGA));
    assertThat(reservation.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Rechazo conserva motivo y estado REJECTED")
  void should_be_rejected_with_reason_when_stock_is_insufficient() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.INSUFFICIENT_STOCK);

    assertThat(reservation.state()).isEqualTo(ReservationState.REJECTED);
    assertThat(reservation.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.INSUFFICIENT_STOCK));
  }

  @Test
  @DisplayName("Producto desconocido también queda REJECTED")
  void should_be_rejected_with_unknown_product_when_product_is_missing() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.UNKNOWN_PRODUCT);

    assertThat(reservation.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.UNKNOWN_PRODUCT));
  }

  @Test
  @DisplayName("Nueva reserva no admite un resultado cancelado")
  void should_reject_cancelled_outcome_when_creating_a_reservation() {
    assertThatThrownBy(
            () ->
                StockReservation.place(
                    SAGA, ORDER, LINES, StockReservationOutcome.RESERVATION_CANCELLED))
        .isInstanceOf(InvalidStockException.class);
  }

  @Test
  @DisplayName("Repetición de una reserva ACTIVE no cambia estado ni líneas")
  void should_repeat_reserved_reply_when_reservation_is_active() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    reservation.pullEvents();

    reservation.repeatReservation(ORDER, List.of(new StockLine(B, 2), new StockLine(A, 3)));

    assertThat(reservation.state()).isEqualTo(ReservationState.ACTIVE);
    assertThat(reservation.pullEvents()).containsExactly(new StockReserved(SAGA));
  }

  @Test
  @DisplayName("Repetición de un rechazo conserva el motivo original")
  void should_repeat_rejection_when_reservation_is_rejected() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.INSUFFICIENT_STOCK);
    reservation.pullEvents();

    reservation.repeatReservation(ORDER, LINES);

    assertThat(reservation.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.INSUFFICIENT_STOCK));
  }

  @Test
  @DisplayName("Comando con otro pedido o líneas distintas es un conflicto")
  void should_conflict_when_order_or_lines_differ_from_known_reservation() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    reservation.pullEvents();

    assertThatThrownBy(() -> reservation.repeatReservation(UUID.randomUUID(), LINES))
        .isInstanceOf(StockReservationConflictException.class);
    assertThatThrownBy(
            () ->
                reservation.repeatReservation(
                    ORDER, List.of(new StockLine(A, 4), new StockLine(B, 2))))
        .isInstanceOf(StockReservationConflictException.class);
    assertThat(reservation.pullEvents()).isEmpty();
  }

  @Test
  @DisplayName("Liberar devuelve las líneas una sola vez y conserva el éxito histórico")
  void should_release_lines_once_when_hold_is_active_and_keep_historical_success() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    reservation.pullEvents();

    assertThat(reservation.release(ORDER)).containsExactlyElementsOf(LINES);
    assertThat(reservation.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(reservation.release(ORDER)).isEmpty();
    assertThat(reservation.pullEvents())
        .containsExactly(new StockReleased(SAGA), new StockReleased(SAGA));

    reservation.repeatReservation(ORDER, LINES);
    assertThat(reservation.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(reservation.pullEvents()).containsExactly(new StockReserved(SAGA));
  }

  @Test
  @DisplayName("Liberar un rechazo no devuelve unidades y conserva su motivo")
  void should_release_without_units_when_reservation_was_rejected() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.UNKNOWN_PRODUCT);
    reservation.pullEvents();

    assertThat(reservation.release(ORDER)).isEmpty();
    assertThat(reservation.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(reservation.pullEvents()).containsExactly(new StockReleased(SAGA));

    reservation.repeatReservation(ORDER, LINES);
    assertThat(reservation.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.UNKNOWN_PRODUCT));
  }

  @Test
  @DisplayName("Compensación anterior a la creación deja marca y fija líneas al llegar la acción")
  void should_keep_early_cancellation_mark_when_reservation_arrives_late() {
    StockReservation mark = StockReservation.cancelledBeforeCreation(SAGA, ORDER);
    assertThat(mark.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(mark.cancelledBeforeCreation()).isTrue();
    assertThat(mark.pullEvents()).containsExactly(new StockReleased(SAGA));

    mark.repeatReservation(ORDER, LINES);
    assertThat(mark.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(mark.lines()).contains(LINES);
    assertThat(mark.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.RESERVATION_CANCELLED));

    mark.repeatReservation(ORDER, LINES);
    assertThat(mark.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.RESERVATION_CANCELLED));
  }

  @Test
  @DisplayName("La marca anticipada rechaza líneas contradictorias")
  void should_conflict_when_late_lines_differ_from_early_mark() {
    StockReservation mark = StockReservation.cancelledBeforeCreation(SAGA, ORDER);
    mark.repeatReservation(ORDER, LINES);
    mark.pullEvents();

    assertThatThrownBy(
            () -> mark.repeatReservation(ORDER, List.of(new StockLine(A, 7), new StockLine(B, 2))))
        .isInstanceOf(StockReservationConflictException.class);
  }

  @Test
  @DisplayName("Recargar la marca anticipada conserva su resultado")
  void should_restore_early_cancellation_mark_when_reloading() {
    StockReservation mark = StockReservation.cancelledBeforeCreation(SAGA, ORDER);
    mark.repeatReservation(ORDER, LINES);

    StockReservation restored =
        StockReservation.restore(
            new StockReservationSnapshot(
                SAGA, ORDER, mark.state(), mark.lines().orElseThrow(), null, true));

    restored.repeatReservation(ORDER, LINES);
    assertThat(restored.pullEvents())
        .containsExactly(new StockRejected(SAGA, StockRejectionReason.RESERVATION_CANCELLED));
  }

  @Test
  @DisplayName("Restaurar combinaciones incoherentes falla")
  void should_reject_incoherent_snapshot_when_restoring() {
    assertThatThrownBy(
            () ->
                StockReservation.restore(
                    new StockReservationSnapshot(
                        SAGA, ORDER, ReservationState.ACTIVE, null, null, false)))
        .isInstanceOf(InvalidStockException.class);
    assertThatThrownBy(
            () ->
                StockReservation.restore(
                    new StockReservationSnapshot(
                        SAGA, ORDER, ReservationState.REJECTED, LINES, null, false)))
        .isInstanceOf(InvalidStockException.class);
    assertThatThrownBy(
            () ->
                StockReservation.restore(
                    new StockReservationSnapshot(
                        SAGA,
                        ORDER,
                        ReservationState.RELEASED,
                        LINES,
                        StockReservationOutcome.RESERVED,
                        true)))
        .isInstanceOf(InvalidStockException.class);
    assertThatThrownBy(
            () ->
                StockReservation.restore(
                    new StockReservationSnapshot(
                        SAGA, ORDER, ReservationState.RELEASED, LINES, null, false)))
        .isInstanceOf(InvalidStockException.class);
  }

  @Test
  @DisplayName("Producto desconocido prevalece sobre insuficiencia en cualquier orden")
  void should_prefer_unknown_product_when_deciding_reservation() {
    Map<UUID, StockBalance> balances = Map.of(A, new StockBalance(A, 1), B, new StockBalance(B, 1));

    UUID unknown = UUID.fromString("55555555-5555-5555-5555-555555555555");
    assertThat(
            StockReservation.decide(
                List.of(new StockLine(A, 3), new StockLine(unknown, 2)), balances))
        .isEqualTo(StockReservationOutcome.UNKNOWN_PRODUCT);
    assertThat(StockReservation.decide(List.of(new StockLine(B, 1), new StockLine(A, 1)), balances))
        .isEqualTo(StockReservationOutcome.RESERVED);
  }

  @Test
  @DisplayName("Los balances resultantes descuentan o devuelven las líneas")
  void should_discount_and_release_balances_when_lines_are_applied() {
    Map<UUID, StockBalance> balances =
        Map.of(A, new StockBalance(A, 10), B, new StockBalance(B, 5));

    assertThat(StockReservation.discounted(LINES, balances))
        .containsExactly(new StockBalance(A, 7), new StockBalance(B, 3));
    assertThat(
            StockReservation.released(
                LINES, Map.of(A, new StockBalance(A, 7), B, new StockBalance(B, 3))))
        .containsExactly(new StockBalance(A, 10), new StockBalance(B, 5));
  }

  @Test
  @DisplayName("Las líneas expuestas no se pueden modificar")
  void should_expose_immutable_lines_when_reservation_is_created() {
    StockReservation reservation =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);

    assertThatThrownBy(() -> reservation.lines().orElseThrow().add(new StockLine(A, 1)))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
