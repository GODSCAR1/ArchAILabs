package com.codeja.master_acdc.inventory.domain.model;

import com.codeja.master_acdc.inventory.domain.exception.InsufficientStockException;
import com.codeja.master_acdc.inventory.domain.exception.InvalidStockException;
import java.util.UUID;

/** Balance disponible de stock para un producto. */
public record StockBalance(UUID productId, int available) {

  /** Umbral de stock bajo, el mismo para todos los productos. */
  static final int LOW_STOCK_THRESHOLD = 5;

  public StockBalance {
    if (productId == null) {
      throw new InvalidStockException("product id must not be null");
    }
    if (available < 0) {
      throw new InvalidStockException("available stock must not be negative");
    }
  }

  public StockBalance reserve(int units) {
    if (units <= 0) {
      throw new InvalidStockException("units must be greater than 0");
    }
    if (units > available) {
      throw new InsufficientStockException(productId, available);
    }
    return new StockBalance(productId, available - units);
  }

  /** Stock bajo: quedan 5 unidades o menos (incluidas). Lo usa el aviso de reposición. */
  public boolean isLow() {
    return available <= LOW_STOCK_THRESHOLD;
  }

  public StockBalance release(int units) {
    if (units <= 0) {
      throw new InvalidStockException("units must be greater than 0");
    }
    long released = (long) available + units;
    if (released > Integer.MAX_VALUE) {
      throw new InvalidStockException("available stock would overflow");
    }
    return new StockBalance(productId, (int) released);
  }
}
