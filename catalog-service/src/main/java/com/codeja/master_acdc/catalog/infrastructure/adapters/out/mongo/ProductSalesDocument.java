package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Documento de la vista de ventas: una fila por producto con su registro de eventos aplicados. */
@Document("product_sales_view")
record ProductSalesDocument(
    @Id UUID productId,
    long unitsSold,
    long reserved,
    Instant lastOrderAt,
    List<UUID> appliedEvents) {

  ProductSalesDocument {
    appliedEvents = List.copyOf(appliedEvents);
  }
}
