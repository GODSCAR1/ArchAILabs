package com.codeja.master_acdc.inventory.api;

import java.util.List;
import java.util.UUID;

public interface StockProjection {
  void publish(List<UUID> productIds);
}
