package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutFailureReason;
import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderConfirmation;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class OrderEventsAdapterTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private final OrderEventsAdapter adapter =
      new OrderEventsAdapter(publisher, jdbc, TraceContext.noop());

  @Test
  @DisplayName("La cancelación se envía al publicador de Spring")
  void should_publish_spring_event_when_order_is_cancelled() {
    var event = new OrderCancelled(UUID.randomUUID(), List.of(), 2, NOW, OrderStatus.PENDING);
    adapter.publish(List.of(event));
    verify(publisher).publishEvent(event);
    verify(jdbc).update(contains("insert into outbox_event"), any(Object[].class));
  }

  @Test
  @DisplayName("La confirmación se escribe en el outbox")
  void should_write_outbox_when_order_is_confirmed() {
    var event =
        new OrderConfirmed(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            3,
            NOW,
            new OrderConfirmation(new BigDecimal("25.30"), OrderStatus.PAYING));
    adapter.publish(List.of(event));
    verify(jdbc).update(contains("insert into outbox_event"), any(Object[].class));
    verifyNoInteractions(publisher);
  }

  @Test
  void should_write_numeric_fixed_amount_when_confirmation_is_published() {
    var amount = new BigDecimal("25.30");
    adapter.publish(
        List.of(
            new OrderConfirmed(
                UUID.randomUUID(),
                List.of(new OrderLine(UUID.randomUUID(), 1)),
                3,
                NOW,
                new OrderConfirmation(amount, OrderStatus.PAYING))));
    var payload = outboxPayload();
    assertThat(payload.path("fixedAmount").isNumber()).isTrue();
    assertThat(payload.path("fixedAmount").decimalValue()).isEqualByComparingTo(amount);
  }

  @Test
  @DisplayName("Importe ausente revierte la confirmación")
  void should_reject_confirmation_when_fixed_amount_is_missing() {
    var event =
        new OrderConfirmed(
            UUID.randomUUID(), List.of(new OrderLine(UUID.randomUUID(), 1)), 3, NOW, null);
    assertThatThrownBy(() -> adapter.publish(List.of(event)))
        .isInstanceOf(IllegalArgumentException.class);
    verifyNoInteractions(jdbc, publisher);
  }

  @Test
  @DisplayName("El reembolso se escribe en el outbox")
  void should_write_outbox_when_refund_is_published() {
    var event =
        new OrderRefunded(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            4,
            NOW,
            OrderStatus.PAID);
    adapter.publish(List.of(event));
    Object[] parameters = outboxParameters();
    assertThat(parameters[5]).isInstanceOf(UUID.class);
    assertThat(JSON.readTree((String) parameters[6]).path("type").asText())
        .isEqualTo("OrderRefunded");
    verifyNoInteractions(publisher);
  }

  @Test
  void should_write_stable_identity_and_message_when_event_is_published() {
    var event =
        new OrderConfirmed(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            3,
            NOW,
            new OrderConfirmation(new BigDecimal("25.30"), OrderStatus.PAYING));
    adapter.publish(List.of(event));
    Object[] parameters = outboxParameters();
    var message = JSON.readTree((String) parameters[6]);
    assertThat(parameters[5]).isInstanceOf(UUID.class);
    assertThat(message.path("eventId").asText()).isEqualTo(parameters[5].toString());
    assertThat(message.path("type").asText()).isEqualTo("OrderConfirmed");
  }

  @Test
  @DisplayName("El rechazo se escribe sin publicar cancelación")
  void should_write_outbox_without_spring_event_when_order_is_rejected() {
    var saga = UUID.randomUUID();
    var event =
        new OrderRejected(
            UUID.randomUUID(),
            List.of(new OrderLine(UUID.randomUUID(), 1)),
            2,
            NOW,
            new OrderRejection(saga, CheckoutFailureReason.PAYMENT_DECLINED));
    adapter.publish(List.of(event));
    var message = JSON.readTree((String) outboxParameters()[6]);
    assertThat(message.path("type").asText()).isEqualTo("OrderRejected");
    assertThat(message.path("payload").path("sagaId").asText()).isEqualTo(saga.toString());
    assertThat(message.path("payload").path("reason").asText()).isEqualTo("PAYMENT_DECLINED");
    verifyNoInteractions(publisher);
  }

  private Object[] outboxParameters() {
    ArgumentCaptor<Object[]> parameters = ArgumentCaptor.forClass(Object[].class);
    verify(jdbc).update(contains("insert into outbox_event"), parameters.capture());
    return parameters.getValue();
  }

  private tools.jackson.databind.JsonNode outboxPayload() {
    return JSON.readTree((String) outboxParameters()[3]);
  }

  @Test
  void should_append_every_event_when_all_payment_transitions_are_published() {
    var order =
        Order.place(UUID.randomUUID(), List.of(new OrderLine(UUID.randomUUID(), 1)), CREATION);
    UUID id = order.id();
    List<OrderLine> lines = order.lines();
    var amount = new BigDecimal("25.30");
    adapter.publish(
        List.of(
            order.pullEvents().getFirst(),
            new OrderPaymentStarted(id, 2, NOW),
            new OrderPaymentAbandoned(id, 3, NOW),
            new OrderPaymentStarted(id, 4, NOW),
            new OrderConfirmed(
                id, lines, 5, NOW, new OrderConfirmation(amount, OrderStatus.PAYING)),
            new OrderRefunded(id, lines, 6, NOW, OrderStatus.PAID)));
    verify(jdbc, times(6)).update(contains("insert into outbox_event"), any(Object[].class));
    verifyNoInteractions(publisher);
  }
}
