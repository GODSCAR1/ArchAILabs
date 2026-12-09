package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class CheckoutEventsOutboxMapperTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("Inicio y recuperación se distinguen de su confirmación")
  void should_distinguish_start_and_recovery_from_confirmation_when_blocking_events_are_mapped() {
    List<OrderCheckoutProgressed> events = blockingEvents();
    var rows = CheckoutEventsOutboxMapper.rows(events, 7, 1);
    assertThat(rows)
        .extracting(CheckoutEventsOutboxMapper.CheckoutOutboxRow::stepIndex)
        .containsExactly(0, 1);
    assertThat(rows.getFirst().type()).isEqualTo("order.checkout-progressed.v2");
    ObjectNode first = envelope(rows.getFirst());
    assertThat(first.path("version").asInt()).isEqualTo(2);
    assertThat(first.path("aggregateVersion").asInt()).isEqualTo(1);
    assertThat(first.path("payload").path("sagaVersion").asInt()).isEqualTo(7);
    assertThat(first.path("payload").path("step").asText()).isEqualTo("PAYMENT_DECLINED");
    ObjectNode second = envelope(rows.get(1));
    assertThat(second.path("payload").path("step").asText()).isEqualTo("RELEASE_STARTED");
    assertThat(second.path("payload").path("compensationStep").asText()).isEqualTo("RELEASE_STOCK");
    assertThat(second.path("payload").path("reason").asText()).isEqualTo("PAYMENT_DECLINED");
    assertThat(second.path("payload").path("deadline").asText()).isEqualTo("2026-12-07T10:15:50Z");
    assertThat(rows.getFirst().payload()).doesNotContain("eventId", "customer", "lines");
  }

  @Test
  void should_emit_one_start_event_when_new_checkout_is_placed() {
    assertThat(saga().pullEvents())
        .singleElement()
        .isInstanceOfSatisfying(
            OrderCheckoutProgressed.class,
            event -> assertThat(event.step()).isEqualTo(CheckoutStep.CHECKOUT_STARTED));
  }

  @Test
  void should_emit_no_event_when_progress_is_restored() {
    assertThat(CheckoutSaga.restore(saga().snapshot()).pullEvents()).isEmpty();
  }

  @Test
  void should_reject_missing_confirmed_version_when_mapping_rows() {
    assertThatThrownBy(() -> CheckoutEventsOutboxMapper.rows(blockingEvents(), 0, 1))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CheckoutEventsOutboxMapper.rows(blockingEvents(), 7, 0))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void should_keep_stable_event_identity_when_rows_are_mapped_again() {
    var row = CheckoutEventsOutboxMapper.rows(blockingEvents(), 7, 1).getFirst();
    UUID eventId = UUID.randomUUID();
    JsonNode first = JSON.readTree(CheckoutEventsOutboxMapper.message(row, eventId));
    JsonNode retry = JSON.readTree(CheckoutEventsOutboxMapper.message(row, eventId));
    assertThat(first.path("eventId").asText()).isEqualTo(eventId.toString());
    assertThat(retry).isEqualTo(first);
    assertThat(first.path("type").asText()).isEqualTo("OrderCheckoutProgressed");
  }

  private static ObjectNode envelope(CheckoutEventsOutboxMapper.CheckoutOutboxRow row) {
    return (ObjectNode)
        JSON.readTree(
            CheckoutEventsOutboxMapper.message(
                row, UUID.fromString("3bbf34f2-a3b8-48e3-9a48-447c406e78b2")));
  }

  private static List<OrderCheckoutProgressed> blockingEvents() {
    var saga = saga();
    saga.on(new CheckoutReply.StockReserved(saga.sagaId()), AT.plusSeconds(5));
    saga.on(new CheckoutReply.PaymentDeclined(saga.sagaId()), AT.plusSeconds(10));
    return saga.pullEvents().stream()
        .filter(OrderCheckoutProgressed.class::isInstance)
        .map(OrderCheckoutProgressed.class::cast)
        .filter(
            event ->
                event.step() == CheckoutStep.PAYMENT_DECLINED
                    || event.step() == CheckoutStep.RELEASE_STARTED)
        .toList();
  }

  private static CheckoutSaga saga() {
    return CheckoutSaga.place(
        new CheckoutData(
            UUID.randomUUID(),
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            new BigDecimal("25.30"),
            Currency.getInstance("COP")),
        new CheckoutPolicy(
            Duration.ofSeconds(10),
            Duration.ofSeconds(30),
            Duration.ofSeconds(30),
            Duration.ofSeconds(10),
            Duration.ofSeconds(30)),
        AT);
  }
}
