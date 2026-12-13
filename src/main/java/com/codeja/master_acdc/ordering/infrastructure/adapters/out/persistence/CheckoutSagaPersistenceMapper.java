package com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailure;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutProgress;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSnapshot;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CompensationStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Traduce el snapshot completo de la SAGA a las columnas de {@code checkout_saga}. */
final class CheckoutSagaPersistenceMapper {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private CheckoutSagaPersistenceMapper() {}

  static CheckoutSagaRow toRow(CheckoutSaga saga) {
    CheckoutSnapshot snapshot = saga.snapshot();
    CheckoutData data = snapshot.data();
    CheckoutProgress progress = snapshot.progress();
    return new CheckoutSagaRow(
        data.sagaId(),
        data.orderId(),
        lines(data.lines()),
        data.total(),
        data.currency().getCurrencyCode(),
        policy(snapshot.policy()),
        progress.state().name(),
        progress.deadline().orElse(null),
        progress.retries(),
        progress.failure().reason().map(CheckoutFailureReason::name).orElse(null),
        progress.failure().step().map(CompensationStep::name).orElse(null),
        progress.paymentRequested());
  }

  static CheckoutSaga toDomain(CheckoutSagaRow row) {
    CheckoutData data =
        new CheckoutData(
            row.sagaId(),
            row.orderId(),
            lines(row.lines()),
            row.total(),
            Currency.getInstance(row.currency()));
    CheckoutPolicy policy = policy(row.policy());
    CheckoutFailure failure =
        new CheckoutFailure(failureReason(row.reason()), compensationStep(row.step()));
    CheckoutProgress progress =
        new CheckoutProgress(
            CheckoutState.valueOf(row.state()),
            Optional.ofNullable(row.deadline()),
            row.retries(),
            failure,
            row.paymentRequested());
    return CheckoutSaga.restore(new CheckoutSnapshot(data, policy, progress));
  }

  static StoredCheckoutSaga toStored(CheckoutSagaRow row, int version, Instant createdAt) {
    return new StoredCheckoutSaga(toDomain(row), version, createdAt);
  }

  private static String lines(List<OrderLine> lines) {
    ArrayNode array = JSON.createArrayNode();
    lines.forEach(
        line ->
            array
                .addObject()
                .put("productId", line.productId().toString())
                .put("quantity", line.quantity()));
    return JSON.writeValueAsString(array);
  }

  private static List<OrderLine> lines(String json) {
    List<OrderLine> lines = new ArrayList<>();
    for (JsonNode line : JSON.readTree(json)) {
      lines.add(
          new OrderLine(
              UUID.fromString(line.path("productId").asText()), line.path("quantity").asInt()));
    }
    return List.copyOf(lines);
  }

  private static String policy(CheckoutPolicy policy) {
    ObjectNode node = JSON.createObjectNode();
    node.put("reservationTimeout", policy.reservationTimeout().toString());
    node.put("paymentTimeout", policy.paymentTimeout().toString());
    node.put("refundTimeout", policy.refundTimeout().toString());
    node.put("releaseTimeout", policy.releaseTimeout().toString());
    node.put("invoiceTimeout", policy.invoiceTimeout().toString());
    return JSON.writeValueAsString(node);
  }

  private static CheckoutPolicy policy(String json) {
    JsonNode node = JSON.readTree(json);
    return new CheckoutPolicy(
        Duration.parse(node.path("reservationTimeout").asText()),
        Duration.parse(node.path("paymentTimeout").asText()),
        Duration.parse(node.path("refundTimeout").asText()),
        Duration.parse(node.path("releaseTimeout").asText()),
        Duration.parse(node.path("invoiceTimeout").asText()));
  }

  private static Optional<CheckoutFailureReason> failureReason(@Nullable String value) {
    return value == null ? Optional.empty() : Optional.of(CheckoutFailureReason.valueOf(value));
  }

  private static Optional<CompensationStep> compensationStep(@Nullable String value) {
    return value == null ? Optional.empty() : Optional.of(CompensationStep.valueOf(value));
  }
}

record CheckoutSagaRow(
    UUID sagaId,
    UUID orderId,
    String lines,
    BigDecimal total,
    String currency,
    String policy,
    String state,
    @Nullable Instant deadline,
    int retries,
    @Nullable String reason,
    @Nullable String step,
    boolean paymentRequested) {}
