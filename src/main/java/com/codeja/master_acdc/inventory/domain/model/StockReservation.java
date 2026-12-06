package com.codeja.master_acdc.inventory.domain.model;

import static java.util.Comparator.comparing;

import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReleased;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.exception.StockReservationConflictException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Reserva durable de una compra identificada por {@code sagaId}. Distingue el estado actual
 * (ACTIVE, REJECTED, RELEASED) del resultado histórico de ReserveStock, que se conserva tras
 * liberar. La compensación cambia el estado, nunca borra la reserva.
 */
public final class StockReservation {
  private final UUID sagaId;
  private final UUID orderId;
  private ReservationState state;
  private @Nullable List<StockLine> lines;
  private @Nullable StockReservationOutcome reserveResult;
  private boolean cancelledBeforeCreation;
  private final List<StockReservationEvent> events = new ArrayList<>();

  private StockReservation(StockReservationSnapshot snapshot) {
    this.sagaId = snapshot.sagaId();
    this.orderId = snapshot.orderId();
    this.state = snapshot.state();
    this.lines = snapshot.lines();
    this.reserveResult = snapshot.reserveResult();
    this.cancelledBeforeCreation = snapshot.cancelledBeforeCreation();
  }

  /** Crea la reserva con el resultado ya decidido por el dominio. */
  public static StockReservation place(
      UUID sagaId, UUID orderId, List<StockLine> lines, StockReservationOutcome result) {
    requireIdentity(sagaId, orderId);
    if (result == StockReservationOutcome.RESERVATION_CANCELLED) {
      throw new InvalidStockException("a new reservation cannot be cancelled");
    }
    ReservationState state =
        result == StockReservationOutcome.RESERVED
            ? ReservationState.ACTIVE
            : ReservationState.REJECTED;
    StockReservation reservation =
        new StockReservation(
            new StockReservationSnapshot(sagaId, orderId, state, normalize(lines), result, false));
    reservation.emitReply();
    return reservation;
  }

  /** Marca durable de una liberación que llegó antes que cualquier ReserveStock. */
  public static StockReservation cancelledBeforeCreation(UUID sagaId, UUID orderId) {
    requireIdentity(sagaId, orderId);
    StockReservation reservation =
        new StockReservation(
            new StockReservationSnapshot(
                sagaId, orderId, ReservationState.RELEASED, null, null, true));
    reservation.emit(new StockReleased(sagaId));
    return reservation;
  }

  /** Reconstruye la reserva desde persistencia, sin reglas de transición. */
  public static StockReservation restore(StockReservationSnapshot snapshot) {
    requireIdentity(snapshot.sagaId(), snapshot.orderId());
    if (snapshot.state() == null) {
      throw new InvalidStockException("reservation state must not be null");
    }
    StockReservation reservation =
        new StockReservation(
            new StockReservationSnapshot(
                snapshot.sagaId(),
                snapshot.orderId(),
                snapshot.state(),
                snapshot.lines() == null ? null : normalize(snapshot.lines()),
                snapshot.reserveResult(),
                snapshot.cancelledBeforeCreation()));
    reservation.validateCoherence();
    return reservation;
  }

  public UUID sagaId() {
    return sagaId;
  }

  public UUID orderId() {
    return orderId;
  }

  public ReservationState state() {
    return state;
  }

  public Optional<List<StockLine>> lines() {
    return Optional.ofNullable(lines);
  }

  public Optional<StockReservationOutcome> reserveResult() {
    return Optional.ofNullable(reserveResult);
  }

  public boolean cancelledBeforeCreation() {
    return cancelledBeforeCreation;
  }

  /**
   * Procesa un ReserveStock sobre una reserva existente: valida la coherencia, fija las líneas si
   * la marca anticipada aún no las conocía y emite la respuesta que corresponde al resultado
   * histórico. No toca saldos.
   */
  public void repeatReservation(UUID orderId, List<StockLine> commandLines) {
    if (!this.orderId.equals(orderId)) {
      throw new StockReservationConflictException(sagaId);
    }
    List<StockLine> normalized = normalize(commandLines);
    if (lines != null && !lines.equals(normalized)) {
      throw new StockReservationConflictException(sagaId);
    }
    if (lines == null) {
      lines = normalized;
    }
    emitReply();
  }

  /** Libera la reserva una sola vez y devuelve las líneas cuyas unidades hay que sumar. */
  public List<StockLine> release(UUID orderId) {
    if (!this.orderId.equals(orderId)) {
      throw new StockReservationConflictException(sagaId);
    }
    List<StockLine> toRelease =
        state == ReservationState.ACTIVE && lines != null ? List.copyOf(lines) : List.of();
    state = ReservationState.RELEASED;
    emit(new StockReleased(sagaId));
    return toRelease;
  }

  /** Recoge los eventos producidos desde la última llamada. */
  public List<StockReservationEvent> pullEvents() {
    List<StockReservationEvent> pulled = List.copyOf(events);
    events.clear();
    return pulled;
  }

  /**
   * Decide el resultado de una reserva nueva antes de escribir ningún saldo: un producto sin
   * registro prevalece sobre la insuficiencia, sea cual sea el orden de las líneas.
   */
  public static StockReservationOutcome decide(
      List<StockLine> lines, Map<UUID, StockBalance> balances) {
    List<StockLine> ordered = normalize(lines);
    for (StockLine line : ordered) {
      if (!balances.containsKey(line.productId())) {
        return StockReservationOutcome.UNKNOWN_PRODUCT;
      }
    }
    for (StockLine line : ordered) {
      StockBalance balance = requireBalance(balances, line.productId());
      if (balance.available() < line.quantity()) {
        return StockReservationOutcome.INSUFFICIENT_STOCK;
      }
    }
    return StockReservationOutcome.RESERVED;
  }

  /** Calcula los balances resultantes de descontar todas las líneas. */
  public static List<StockBalance> discounted(
      List<StockLine> lines, Map<UUID, StockBalance> balances) {
    List<StockBalance> result = new ArrayList<>();
    for (StockLine line : normalize(lines)) {
      result.add(requireBalance(balances, line.productId()).reserve(line.quantity()));
    }
    return List.copyOf(result);
  }

  /** Calcula los balances resultantes de devolver las líneas guardadas. */
  public static List<StockBalance> released(
      List<StockLine> lines, Map<UUID, StockBalance> balances) {
    List<StockBalance> result = new ArrayList<>();
    for (StockLine line : normalize(lines)) {
      result.add(requireBalance(balances, line.productId()).release(line.quantity()));
    }
    return List.copyOf(result);
  }

  private void emitReply() {
    if (cancelledBeforeCreation) {
      emit(new StockRejected(sagaId, StockRejectionReason.RESERVATION_CANCELLED));
    } else if (state == ReservationState.ACTIVE) {
      emit(new StockReserved(sagaId));
    } else if (state == ReservationState.REJECTED) {
      emit(new StockRejected(sagaId, rejectionReason()));
    } else if (reserveResult == StockReservationOutcome.RESERVED) {
      emit(new StockReserved(sagaId));
    } else if (reserveResult != null) {
      emit(new StockRejected(sagaId, rejectionReason()));
    } else {
      throw new InvalidStockException("a released reservation has no historical result");
    }
  }

  private StockRejectionReason rejectionReason() {
    StockReservationOutcome result = reserveResult;
    if (result == null) {
      throw new InvalidStockException("a rejection needs its original result");
    }
    return switch (result) {
      case INSUFFICIENT_STOCK -> StockRejectionReason.INSUFFICIENT_STOCK;
      case UNKNOWN_PRODUCT -> StockRejectionReason.UNKNOWN_PRODUCT;
      case RESERVATION_CANCELLED -> StockRejectionReason.RESERVATION_CANCELLED;
      case RESERVED -> throw new InvalidStockException("a reserved outcome is not a rejection");
    };
  }

  private void validateCoherence() {
    if (cancelledBeforeCreation) {
      validateCancelledMark();
      return;
    }
    if (state == ReservationState.ACTIVE) {
      validateActive();
    } else if (state == ReservationState.REJECTED) {
      validateRejected();
    } else {
      validateReleasedAction();
    }
  }

  private void validateCancelledMark() {
    if (state != ReservationState.RELEASED || reserveResult != null) {
      throw new InvalidStockException("cancelledBeforeCreation requires a released mark");
    }
  }

  private void validateActive() {
    if (lines == null || reserveResult != StockReservationOutcome.RESERVED) {
      throw new InvalidStockException("an active reservation needs lines and a reserved outcome");
    }
  }

  private void validateRejected() {
    if (lines == null
        || reserveResult == null
        || reserveResult == StockReservationOutcome.RESERVED
        || reserveResult == StockReservationOutcome.RESERVATION_CANCELLED) {
      throw new InvalidStockException("a rejected reservation needs its original rejection");
    }
  }

  private void validateReleasedAction() {
    if (reserveResult == null) {
      throw new InvalidStockException("a released action needs its historical result");
    }
  }

  private void emit(StockReservationEvent event) {
    events.add(event);
  }

  private static List<StockLine> normalize(List<StockLine> lines) {
    if (lines == null || lines.isEmpty()) {
      throw new InvalidStockException("reservation lines must not be empty");
    }
    List<StockLine> ordered = lines.stream().sorted(comparing(StockLine::productId)).toList();
    Set<UUID> products = new HashSet<>();
    for (StockLine line : ordered) {
      if (!products.add(line.productId())) {
        throw new InvalidStockException("reservation lines must not repeat a product");
      }
    }
    return ordered;
  }

  private static StockBalance requireBalance(Map<UUID, StockBalance> balances, UUID productId) {
    StockBalance balance = balances.get(productId);
    if (balance == null) {
      throw new InvalidStockException("stock balance missing for product: " + productId);
    }
    return balance;
  }

  private static void requireIdentity(UUID sagaId, UUID orderId) {
    if (sagaId == null) {
      throw new InvalidStockException("saga id must not be null");
    }
    if (orderId == null) {
      throw new InvalidStockException("order id must not be null");
    }
  }
}
