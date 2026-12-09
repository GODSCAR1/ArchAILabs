package com.codeja.master_acdc.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.exception.StockReservationConflictException;
import com.codeja.master_acdc.inventory.domain.model.ReservationState;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockRejectionReason;
import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.model.StockReservationOutcome;
import com.codeja.master_acdc.inventory.domain.port.CheckoutStock;
import com.codeja.master_acdc.inventory.domain.port.PublishStockReservationEvents;
import com.codeja.master_acdc.inventory.domain.port.StockReservations;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class InventoryCheckoutServicesTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("22222222-2222-2222-2222-222222222222");
  private static final UUID A = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID B = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final List<StockLine> LINES = List.of(new StockLine(A, 3), new StockLine(B, 2));

  private final StockReservations reservations = mock(StockReservations.class);
  private final CheckoutStock stock = mock(CheckoutStock.class);
  private final PublishStockReservationEvents replies = mock(PublishStockReservationEvents.class);

  @Test
  @DisplayName("Producto desconocido no escribe saldos y persiste el rechazo")
  void should_reject_unknown_product_when_balance_is_missing() {
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.empty());
    when(stock.findForUpdate(any())).thenReturn(Map.of(A, new StockBalance(A, 10)));

    StockReservationEvent reply =
        reserveService().reserve(new ReserveCheckoutStockCommand(SAGA, ORDER, LINES));

    assertThat(reply).isEqualTo(new StockRejected(SAGA, StockRejectionReason.UNKNOWN_PRODUCT));
    verify(stock, never()).saveAll(any());
    assertThat(saved().state()).isEqualTo(ReservationState.REJECTED);
  }

  @Test
  @DisplayName("Insuficiencia no escribe ningún saldo")
  void should_not_write_balances_when_any_line_is_insufficient() {
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.empty());
    when(stock.findForUpdate(any()))
        .thenReturn(Map.of(A, new StockBalance(A, 10), B, new StockBalance(B, 1)));

    StockReservationEvent reply =
        reserveService().reserve(new ReserveCheckoutStockCommand(SAGA, ORDER, LINES));

    assertThat(reply).isEqualTo(new StockRejected(SAGA, StockRejectionReason.INSUFFICIENT_STOCK));
    verify(stock, never()).saveAll(any());
  }

  @Test
  @DisplayName("Una reserva disponible descuenta todas las líneas y responde StockReserved")
  void should_discount_all_lines_when_stock_is_available() {
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.empty());
    when(stock.findForUpdate(any()))
        .thenReturn(Map.of(A, new StockBalance(A, 10), B, new StockBalance(B, 5)));

    StockReservationEvent reply =
        reserveService().reserve(new ReserveCheckoutStockCommand(SAGA, ORDER, LINES));

    assertThat(reply).isEqualTo(new StockReserved(SAGA));
    ArgumentCaptor<java.util.Collection<StockBalance>> captured =
        ArgumentCaptor.forClass(java.util.Collection.class);
    verify(stock).saveAll(captured.capture());
    assertThat(captured.getValue()).containsExactly(new StockBalance(A, 7), new StockBalance(B, 3));
    assertThat(saved().state()).isEqualTo(ReservationState.ACTIVE);
  }

  @Test
  @DisplayName("Una repetición no lee saldos y devuelve el resultado histórico")
  void should_skip_balances_when_reservation_is_repeated() {
    StockReservation active =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    active.pullEvents();
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.of(active));

    StockReservationEvent reply =
        reserveService().reserve(new ReserveCheckoutStockCommand(SAGA, ORDER, LINES));

    assertThat(reply).isEqualTo(new StockReserved(SAGA));
    verify(stock, never()).findForUpdate(any());
    verify(stock, never()).saveAll(any());
  }

  @Test
  @DisplayName("Las líneas contradictorias de una saga se rechazan sin respuesta")
  void should_propagate_conflict_when_lines_differ_from_stored_reservation() {
    StockReservation active =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    active.pullEvents();
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.of(active));

    assertThatThrownBy(
            () ->
                reserveService()
                    .reserve(
                        new ReserveCheckoutStockCommand(
                            SAGA, ORDER, List.of(new StockLine(A, 9), new StockLine(B, 2)))))
        .isInstanceOf(StockReservationConflictException.class);
    verify(replies, never()).publish(any());
  }

  @Test
  @DisplayName("La liberación normal devuelve las líneas guardadas una vez")
  void should_return_stored_lines_when_active_reservation_is_released() {
    StockReservation active =
        StockReservation.place(SAGA, ORDER, LINES, StockReservationOutcome.RESERVED);
    active.pullEvents();
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.of(active));
    when(stock.findForUpdate(any()))
        .thenReturn(Map.of(A, new StockBalance(A, 7), B, new StockBalance(B, 3)));

    StockReservationEvent reply =
        releaseService().release(new ReleaseCheckoutStockCommand(SAGA, ORDER));

    assertThat(reply).isEqualTo(new StockReleased(SAGA));
    ArgumentCaptor<java.util.Collection<StockBalance>> captured =
        ArgumentCaptor.forClass(java.util.Collection.class);
    verify(stock).saveAll(captured.capture());
    assertThat(captured.getValue())
        .containsExactly(new StockBalance(A, 10), new StockBalance(B, 5));
    assertThat(saved().state()).isEqualTo(ReservationState.RELEASED);
  }

  @Test
  @DisplayName("Compensación sin reserva deja marca sin tocar saldos")
  void should_leave_mark_when_release_arrives_before_reservation() {
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.empty());

    StockReservationEvent reply =
        releaseService().release(new ReleaseCheckoutStockCommand(SAGA, ORDER));

    assertThat(reply).isEqualTo(new StockReleased(SAGA));
    verify(stock, never()).findForUpdate(any());
    verify(stock, never()).saveAll(any());
    StockReservation saved = saved();
    assertThat(saved.state()).isEqualTo(ReservationState.RELEASED);
    assertThat(saved.cancelledBeforeCreation()).isTrue();
  }

  @Test
  @DisplayName("Solo se publican eventos producidos por el agregado")
  void should_publish_aggregate_events_when_command_is_valid() {
    when(reservations.findForUpdate(SAGA)).thenReturn(Optional.empty());
    when(stock.findForUpdate(any()))
        .thenReturn(Map.of(A, new StockBalance(A, 10), B, new StockBalance(B, 5)));

    reserveService().reserve(new ReserveCheckoutStockCommand(SAGA, ORDER, LINES));

    ArgumentCaptor<List<StockReservationEvent>> captured = listCaptor();
    verify(replies).publish(captured.capture());
    assertThat(captured.getValue()).containsExactly(new StockReserved(SAGA));
  }

  private ReserveCheckoutStockService reserveService() {
    return new ReserveCheckoutStockService(reservations, stock, replies);
  }

  private ReleaseCheckoutStockService releaseService() {
    return new ReleaseCheckoutStockService(reservations, stock, replies);
  }

  private StockReservation saved() {
    ArgumentCaptor<StockReservation> captured = ArgumentCaptor.forClass(StockReservation.class);
    verify(reservations).save(captured.capture());
    return captured.getValue();
  }

  private static ArgumentCaptor<List<StockReservationEvent>> listCaptor() {
    return ArgumentCaptor.forClass(List.class);
  }
}
