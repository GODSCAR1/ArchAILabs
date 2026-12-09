package com.codeja.master_acdc.inventory.application.port;

import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;
import java.util.UUID;

/** Comando de checkout que Inventario entiende (ReserveStock y ReleaseStock v1). */
public sealed interface CheckoutStockCommand
    permits ReserveCheckoutStockCommand, ReleaseCheckoutStockCommand {

  UUID sagaId();

  UUID orderId();

  /** Líneas conocidas del comando; vacías en una liberación. */
  List<StockLine> lines();
}
