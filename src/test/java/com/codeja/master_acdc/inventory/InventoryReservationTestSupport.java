package com.codeja.master_acdc.inventory;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockCommand;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.domain.event.StockRejected;
import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.event.StockReserved;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;

/** Base de los IT no protegidos que reservan por el participante de checkout. */
public abstract class InventoryReservationTestSupport extends IntegrationTest {
  @Autowired protected ReserveCheckoutStockUseCase reserveCheckout;

  protected StockReservationEvent reserve(List<StockLine> lines) {
    return reserveCheckout.reserve(
        new ReserveCheckoutStockCommand(UUID.randomUUID(), UUID.randomUUID(), lines));
  }

  protected static boolean reserved(StockReservationEvent event) {
    return event instanceof StockReserved;
  }

  protected static String rejection(StockReservationEvent event) {
    return event instanceof StockRejected rejected ? rejected.reason().name() : null;
  }
}
