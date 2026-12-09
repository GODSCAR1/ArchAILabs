package com.codeja.master_acdc.inventory.api;

import com.codeja.master_acdc.inventory.application.port.ReleaseStockUseCase;
import com.codeja.master_acdc.inventory.domain.model.StockLine;
import java.util.List;

/**
 * API pública de liberación legada de inventario.
 *
 * <p>La transacción REQUIRED vive en el adaptador de configuración: se une a la del pedido cuando
 * existe y abre la suya cuando la fachada se invoca sola.
 */
public class InventoryFacade {

  private final ReleaseStockUseCase releaseStockUseCase;

  public InventoryFacade(ReleaseStockUseCase releaseStockUseCase) {
    this.releaseStockUseCase = releaseStockUseCase;
  }

  public void release(List<StockLine> lines) {
    releaseStockUseCase.release(lines);
  }
}
