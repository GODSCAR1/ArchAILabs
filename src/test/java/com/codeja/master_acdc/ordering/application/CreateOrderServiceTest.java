package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.CLOCK;
import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;

import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InsufficientStockException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidQuantityException;
import com.codeja.master_acdc.ordering.domain.exception.UnknownProductException;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.model.RequestedOrderLine;
import com.codeja.master_acdc.ordering.domain.model.ReservationOutcome;
import com.codeja.master_acdc.ordering.domain.port.FindCustomerName;
import com.codeja.master_acdc.ordering.domain.port.FindProductNames;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.StockReserver;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CreateOrderServiceTest {

  private static final UUID CUSTOMER = UUID.fromString("550e8400-e29b-41d4-a716-446655440000");
  private static final UUID A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID B = UUID.fromString("22222222-2222-2222-2222-222222222222");

  private final OrderRepository orderRepository = mock(OrderRepository.class);
  private final StockReserver stockReserver = mock(StockReserver.class);
  private final PublishOrderEvents events = mock(PublishOrderEvents.class);
  private final FindProductNames products = mock(FindProductNames.class);
  private final FindCustomerName customers = mock(FindCustomerName.class);
  private final PrepareOrderService service =
      new PrepareOrderService(
          new CreateOrderService(orderRepository, stockReserver, events),
          products,
          customers,
          CLOCK);

  @Test
  void should_create_pending_order_when_reservation_succeeds() {
    given(stockReserver.reserve(List.of(new OrderLine(A, 3), new OrderLine(B, 2))))
        .willReturn(ReservationOutcome.RESERVED);

    var order =
        service.create(
            new PlaceOrderCommand(
                CUSTOMER, List.of(new RequestedOrderLine(B, 2), new RequestedOrderLine(A, 3))));

    assertThat(order.status()).isEqualTo(OrderStatus.PENDING);
    assertThat(order.lines()).containsExactly(new OrderLine(B, 2), new OrderLine(A, 3));
    var saved =
        org.mockito.ArgumentCaptor.forClass(
            com.codeja.master_acdc.ordering.domain.model.Order.class);
    then(orderRepository).should().save(saved.capture());
    assertThat(saved.getValue().customerId()).isEqualTo(CUSTOMER);
    assertThat(saved.getValue().id()).isEqualTo(order.id());
    assertThat(order.version()).isEqualTo(1);
    assertThat(placedEvent().aggregateVersion()).isEqualTo(1);
    then(products).should().findByIds(List.of(B, A));
  }

  @Test
  void should_report_insufficient_stock_when_reservation_rejected() {
    given(stockReserver.reserve(any())).willReturn(ReservationOutcome.INSUFFICIENT_STOCK);

    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 3)))))
        .isInstanceOf(InsufficientStockException.class);

    then(orderRepository).should(never()).save(any());
    verifyNoInteractions(events);
  }

  @Test
  void should_report_unknown_product_when_reservation_reports_unknown() {
    given(stockReserver.reserve(any())).willReturn(ReservationOutcome.UNKNOWN_PRODUCT);

    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 3)))))
        .isInstanceOf(UnknownProductException.class);

    then(orderRepository).should(never()).save(any());
    verifyNoInteractions(events);
  }

  @Test
  void should_capture_partial_names_when_catalog_omits_a_product() {
    given(stockReserver.reserve(any())).willReturn(ReservationOutcome.RESERVED);
    given(products.findByIds(List.of(A, B))).willReturn(Optional.of(Map.of(A, "Producto")));
    given(customers.findById(CUSTOMER)).willReturn(Optional.of("Cliente"));
    service.create(
        new PlaceOrderCommand(
            CUSTOMER, List.of(new RequestedOrderLine(A, 1), new RequestedOrderLine(B, 2))));
    var placed = placedEvent();
    assertThat(placed.creation().customerName()).isEqualTo("Cliente");
    assertThat(placed.creation().placedAt()).isEqualTo(NOW);
    assertThat(placed.creation().productNames()).containsExactlyEntriesOf(Map.of(A, "Producto"));
    then(products).should().findByIds(List.of(A, B));
  }

  @Test
  void should_create_with_unknown_names_when_lookups_have_no_result() {
    given(stockReserver.reserve(any())).willReturn(ReservationOutcome.RESERVED);
    given(products.findByIds(any())).willReturn(Optional.empty());
    service.create(new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 1))));
    var placed = placedEvent();
    assertThat(placed.creation().customerName()).isNull();
    assertThat(placed.creation().productNames()).isEmpty();
    assertThat(placed.lines()).containsExactly(new OrderLine(A, 1));
  }

  @Test
  void should_validate_before_lookups_when_request_is_invalid() {
    assertThatThrownBy(() -> service.create(new PlaceOrderCommand(CUSTOMER, List.of())))
        .isInstanceOf(EmptyOrderException.class);
    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 0)))))
        .isInstanceOf(InvalidQuantityException.class);
    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(
                        CUSTOMER,
                        List.of(new RequestedOrderLine(A, 1), new RequestedOrderLine(A, 2)))))
        .isInstanceOf(DuplicateProductException.class);
    verifyNoInteractions(products, customers, orderRepository, stockReserver, events);
  }

  @Test
  void should_propagate_failure_when_event_cannot_be_written() {
    given(stockReserver.reserve(any())).willReturn(ReservationOutcome.RESERVED);
    doThrow(new IllegalStateException("event write failed")).when(events).publish(any());
    assertThatThrownBy(
            () ->
                service.create(
                    new PlaceOrderCommand(CUSTOMER, List.of(new RequestedOrderLine(A, 1)))))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("event write failed");
    then(orderRepository).should().save(any());
  }

  private OrderPlaced placedEvent() {
    ArgumentCaptor<List<OrderEvent>> pending = ArgumentCaptor.captor();
    then(events).should().publish(pending.capture());
    assertThat(pending.getValue()).hasSize(1);
    return (OrderPlaced) pending.getValue().getFirst();
  }
}
