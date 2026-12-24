package com.codeja.master_acdc.ordering.domain.model;

import java.util.Map;
import java.util.UUID;

/** Unidades pedidas de cada producto. */
public final class LineUnits {

  private LineUnits() {}

  public static int of(Map<UUID, Integer> unitsByProduct, UUID productId) {
    return unitsByProduct.get(productId);
  }
}
