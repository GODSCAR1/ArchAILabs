package com.codeja.master_acdc.inventory.domain.port;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface StockAvailability {
  Map<UUID, Integer> findByProductIds(List<UUID> productIds);
}
