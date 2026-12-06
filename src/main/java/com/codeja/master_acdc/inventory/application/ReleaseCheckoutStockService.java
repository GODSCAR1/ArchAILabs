package com.codeja.master_acdc.inventory.application;

import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import com.codeja.master_acdc.inventory.domain.model.StockReservation;
import com.codeja.master_acdc.inventory.domain.port.CheckoutStock;
import com.codeja.master_acdc.inventory.domain.port.PublishStockReservationEvents;
import com.codeja.master_acdc.inventory.domain.port.StockReservations;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Compensación de checkout: libera una sola vez las líneas guardadas y siempre responde. */
public final class ReleaseCheckoutStockService implements ReleaseCheckoutStockUseCase {

  private final StockReservations reservations;
  private final CheckoutStock stock;
  private final PublishStockReservationEvents replies;

  public ReleaseCheckoutStockService(
      StockReservations reservations, CheckoutStock stock, PublishStockReservationEvents replies) {
    this.reservations = reservations;
    this.stock = stock;
    this.replies = replies;
  }

  @Override
  public StockReservationEvent release(ReleaseCheckoutStockCommand command) {
    Optional<StockReservation> existing = reservations.findForUpdate(command.sagaId());
    StockReservation reservation =
        existing.orElseGet(
            () -> StockReservation.cancelledBeforeCreation(command.sagaId(), command.orderId()));
    if (existing.isPresent()) {
      releaseStock(reservation.release(command.orderId()));
    }
    reservations.save(reservation);
    return publish(reservation);
  }

  private void releaseStock(List<StockLine> lines) {
    if (lines.isEmpty()) {
      return;
    }
    Map<UUID, StockBalance> balances =
        stock.findForUpdate(lines.stream().map(StockLine::productId).distinct().toList());
    stock.saveAll(StockReservation.released(lines, balances));
  }

  private StockReservationEvent publish(StockReservation reservation) {
    List<StockReservationEvent> events = reservation.pullEvents();
    if (events.isEmpty()) {
      throw new InvalidStockException("a checkout command must produce a reply");
    }
    replies.publish(events);
    return events.getFirst();
  }
}
