package com.codeja.master_acdc.catalog.domain.port;

import java.time.Instant;
import java.util.UUID;

/**
 * Effects over the product sales view. Each call is atomic and idempotent per product and event.
 */
public interface ProductSalesView {

  void recordReservation(UUID productId, int quantity, UUID eventId, Instant occurredAt);

  void recordSale(UUID productId, int quantity, UUID eventId, Instant occurredAt);

  void releaseReservation(UUID productId, int quantity, UUID eventId, Instant occurredAt);

  void revertSale(UUID productId, int quantity, UUID eventId, Instant occurredAt);
}
