package com.codeja.master_acdc.inventory.application;

import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.model.StockReservationOutcome;
import com.codeja.master_acdc.inventory.domain.port.CheckoutStock;
import com.codeja.master_acdc.inventory.domain.port.PublishStockReservationEvents;
import com.codeja.master_acdc.inventory.domain.port.StockReservations;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Reserva de checkout todo o nada, decidida en dominio antes de escribir ningún saldo. */
public final class ReserveCheckoutStockService implements ReserveCheckoutStockUseCase {

  private final StockReservations reservations;
  private final CheckoutStock stock;
  private final PublishStockReservationEvents replies;

  public ReserveCheckoutStockService(
      StockReservations reservations, CheckoutStock stock, PublishStockReservationEvents replies) {
    this.reservations = reservations;
    this.stock = stock;
    this.replies = replies;
  }

  @Override
  public StockReservationEvent reserve(ReserveCheckoutStockCommand command) {
    Optional<StockReservation> existing = reservations.findForUpdate(command.sagaId());
    if (existing.isPresent()) {
      return repeat(existing.get(), command);
    }
    return reserveNew(command);
  }

  private StockReservationEvent repeat(
      StockReservation reservation, ReserveCheckoutStockCommand command) {
    reservation.repeatReservation(command.orderId(), command.lines());
    reservations.save(reservation);
    return publish(reservation);
  }

  private StockReservationEvent reserveNew(ReserveCheckoutStockCommand command) {
    Map<UUID, StockBalance> balances = stock.findForUpdate(productIds(command.lines()));
    StockReservationOutcome outcome = StockReservation.decide(command.lines(), balances);
    if (outcome == StockReservationOutcome.RESERVED) {
      stock.saveAll(StockReservation.discounted(command.lines(), balances));
    }
    StockReservation reservation =
        StockReservation.place(command.sagaId(), command.orderId(), command.lines(), outcome);
    reservations.save(reservation);
    return publish(reservation);
  }

  private StockReservationEvent publish(StockReservation reservation) {
    List<StockReservationEvent> events = reservation.pullEvents();
    if (events.isEmpty()) {
      throw new InvalidStockException("a checkout command must produce a reply");
    }
    replies.publish(events);
    return events.getFirst();
  }

  private static List<UUID> productIds(List<StockLine> lines) {
    return lines.stream().map(StockLine::productId).distinct().toList();
  }
}
