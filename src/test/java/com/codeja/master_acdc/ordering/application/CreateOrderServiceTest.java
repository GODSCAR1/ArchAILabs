package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.CREATION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.port.PreparedOrder;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CreateOrderServiceTest {

  private static final UUID CUSTOMER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  private final OrderRepository orderRepository = mock(OrderRepository.class);
  private final StartCheckoutUseCase checkout = mock(StartCheckoutUseCase.class);
  private final PublishOrderEvents events = mock(PublishOrderEvents.class);
  private final CreateOrderService service =
      new CreateOrderService(orderRepository, checkout, events);

  @Test
  void should_create_pending_order_when_checkout_starts() {
    var order = service.create(prepared());

    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.pricesFromCache()).isFalse();
    assertThat(order.lines()).containsExactly(new OrderLine(B, 2), new OrderLine(A, 3));
    var saved = ArgumentCaptor.forClass(Order.class);
    then(orderRepository).should().save(saved.capture());
    assertThat(saved.getValue().customerId()).isEqualTo(CUSTOMER);
    assertThat(saved.getValue().id()).isEqualTo(order.id());
    assertThat(order.version()).isEqualTo(1);
    assertThat(placedEvent().aggregateVersion()).isEqualTo(1);
    then(checkout)
        .should()
        .start(
            new StartCheckoutCommand(
                order.id(), order.id(), new BigDecimal("500.00"), Currency.getInstance("COP")));
    var sequence = org.mockito.Mockito.inOrder(orderRepository, events, checkout);
    sequence.verify(orderRepository).save(any());
    sequence.verify(events).publish(any());
    sequence.verify(checkout).start(any());
  }

  @Test
  void should_stop_before_checkout_when_order_cannot_be_saved() {
    doThrow(new IllegalStateException("order write failed")).when(orderRepository).save(any());
    assertThatThrownBy(() -> service.create(prepared()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("order write failed");
    verifyNoInteractions(events, checkout);
  }

  @Test
  void should_propagate_failure_when_checkout_cannot_start() {
    given(checkout.start(any())).willThrow(new IllegalStateException("checkout write failed"));
    assertThatThrownBy(() -> service.create(prepared()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("checkout write failed");
    then(orderRepository).should().save(any());
    assertThat(placedEvent().lines()).containsExactlyElementsOf(prepared().lines());
  }

  @Test
  void should_propagate_failure_when_event_cannot_be_written() {
    doThrow(new IllegalStateException("event write failed")).when(events).publish(any());
    assertThatThrownBy(() -> service.create(prepared()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("event write failed");
    then(orderRepository).should().save(any());
    verifyNoInteractions(checkout);
  }

  @Test
  void should_report_prices_from_cache_when_prepared_with_known_prices() {
    var cached =
        new PreparedOrder(
            CUSTOMER,
            List.of(new OrderLine(B, 2), new OrderLine(A, 3)),
            CREATION,
            new BigDecimal("500.00"),
            Currency.getInstance("COP"),
            true);

    assertThat(service.create(cached).pricesFromCache()).isTrue();
  }

  private PreparedOrder prepared() {
    return new PreparedOrder(
        CUSTOMER,
        List.of(new OrderLine(B, 2), new OrderLine(A, 3)),
        CREATION,
        new BigDecimal("500.00"),
        Currency.getInstance("COP"),
        false);
  }

  private OrderPlaced placedEvent() {
    ArgumentCaptor<List<OrderEvent>> pending = ArgumentCaptor.captor();
    then(events).should().publish(pending.capture());
    assertThat(pending.getValue()).hasSize(1);
    return (OrderPlaced) pending.getValue().getFirst();
  }
}
