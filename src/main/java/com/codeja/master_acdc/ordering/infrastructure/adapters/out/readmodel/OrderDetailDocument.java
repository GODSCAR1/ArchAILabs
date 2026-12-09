package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.data.annotation.Id;

record OrderDetailDocument(
    @Id UUID id,
    UUID customerId,
    String customerName,
    Instant placedAt,
    List<Line> lines,
    OrderStatus status,
    int version,
    List<History> history,
    boolean imported,
    boolean snapshotComplete,
    @Nullable Rejection rejection) {
  record Line(UUID productId, int quantity, String productName) {}

  record History(OrderStatus status, Instant at) {}

  /** Motivo versionado: solo se expone si su versión coincide con la del pedido visible. */
  record Rejection(String reason, int aggregateVersion) {}
}
