package com.codeja.master_acdc.ordering.application;

import static com.codeja.master_acdc.ordering.OrderFixtures.NOW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutCommand;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutReply;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutState;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutStep;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderLine;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Currency;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

class StartCheckoutServiceTest {
  private static final UUID SAGA = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ORDER = UUID.fromString("33333333-3333-3333-3333-333333333333");
  private static final UUID OTHER_ORDER = UUID.fromString("44444444-4444-4444-4444-444444444444");
  private static final UUID PRODUCT = UUID.fromString("55555555-5555-5555-5555-555555555555");
  private static final UUID CUSTOMER = UUID.fromString("66666666-6666-6666-6666-666666666666");
  private static final Currency EUR = Currency.getInstance("EUR");
  private static final Currency USD = Currency.getInstance("USD");
  private static final CheckoutPolicy POLICY =
      new CheckoutPolicy(
          Duration.ofSeconds(10),
          Duration.ofSeconds(30),
          Duration.ofSeconds(30),
          Duration.ofSeconds(10),
          Duration.ofSeconds(30));

  private final CheckoutSagaStore store = mock(CheckoutSagaStore.class);
  private final EnqueueCheckoutCommands commands = mock(EnqueueCheckoutCommands.class);
  private final OrderRepository orders = mock(OrderRepository.class);
  private final PublishCheckoutEvents checkoutEvents = mock(PublishCheckoutEvents.class);
  private final StartCheckoutService service =
      new StartCheckoutService(
          store,
          commands,
          orders,
          new CheckoutContext(POLICY, com.codeja.master_acdc.ordering.OrderFixtures.CLOCK),
          checkoutEvents);

  @Test
  @DisplayName("Inicio durable solicita una reserva")
  void should_persist_and_enqueue_reservation_when_starting_a_pending_order() {
    givenPendingOrder(ORDER);
    givenNoSaga();

    CheckoutDetail detail = service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR));

    assertThat(detail.progress().state()).isEqualTo(CheckoutState.RESERVING_STOCK);
    assertThat(detail.progress().deadline()).contains(NOW.plusSeconds(10));
    assertThat(detail.progress().retries()).isZero();
    CheckoutSaga saved = savedSaga();
    assertThat(saved.sagaId()).isEqualTo(SAGA);
    assertThat(saved.orderId()).isEqualTo(ORDER);
    assertThat(saved.lines()).containsExactly(new OrderLine(PRODUCT, 2));
    verify(commands).enqueue(List.of(new CheckoutCommand.ReserveStock(SAGA, ORDER, saved.lines())));
    verify(orders, never()).save(any());
  }

  @Test
  @DisplayName("Cadencia independiente conserva la política de cada compra")
  void should_use_new_policy_when_starting_another_saga() {
    givenPendingOrder(ORDER);
    givenNoSaga();
    CheckoutPolicy renewed =
        new CheckoutPolicy(
            Duration.ofSeconds(11),
            Duration.ofSeconds(31),
            Duration.ofSeconds(31),
            Duration.ofSeconds(11),
            Duration.ofSeconds(30));
    StartCheckoutService updated =
        new StartCheckoutService(
            store,
            commands,
            orders,
            new CheckoutContext(renewed, com.codeja.master_acdc.ordering.OrderFixtures.CLOCK),
            checkoutEvents);

    updated.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR));

    CheckoutSaga saved = savedSaga();
    assertThat(saved.policy()).isEqualTo(renewed);
    assertThat(saved.deadline()).contains(NOW.plusSeconds(11));
  }

  @Test
  @DisplayName("Pedido inválido impide iniciar la compra")
  void should_reject_start_when_order_is_missing_or_not_pending() {
    when(orders.findVisibleById(OTHER_ORDER, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.empty());
    assertThatThrownBy(
            () -> service.start(command(SAGA, OTHER_ORDER, new BigDecimal("25.30"), EUR)))
        .isInstanceOf(OrderNotFoundException.class);

    givenOrder(ORDER, OrderStatus.PAID);
    givenNoSaga();
    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR)))
        .isInstanceOf(OrderNotConfirmableException.class);

    verify(store, never()).save(any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(commands);
  }

  @ParameterizedTest
  @ValueSource(strings = {"-1", "100000000000000000", "25.301"})
  @DisplayName("Importe incompatible no deja progreso parcial")
  void should_reject_start_when_amount_is_outside_contract(String total) {
    givenPendingOrder(ORDER);
    givenNoSaga();

    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal(total), EUR)))
        .isInstanceOf(InvalidCheckoutException.class);

    verifyNoInteractions(store, commands);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "25.3000", "99999999999999999.99"})
  @DisplayName("Importes exactos de frontera se conservan")
  void should_conserve_exact_amount_when_starting(String total) {
    givenPendingOrder(ORDER);
    givenNoSaga();

    service.start(command(SAGA, ORDER, new BigDecimal(total), EUR));

    assertThat(savedSaga().total()).isEqualByComparingTo(total);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("existingProgress")
  @DisplayName("Inicio repetido devuelve el progreso existente")
  void should_return_existing_progress_when_repeating_a_compatible_start(
      String name, CheckoutSaga existing) {
    givenOrder(ORDER, OrderStatus.PAID);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(existing, 4, NOW)));
    when(orders.findVisibleById(ORDER, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.of(order(ORDER, OrderStatus.PAID)));

    CheckoutDetail detail = service.start(command(SAGA, ORDER, new BigDecimal("25.3000"), EUR));

    assertThat(detail.progress()).isEqualTo(existing.snapshot().progress());
    verify(store, never()).save(any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(commands);
  }

  @Test
  @DisplayName("Inicio incompatible no altera la compra")
  void should_reject_start_when_existing_identity_is_incompatible() {
    givenOrder(ORDER, OrderStatus.PENDING);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(placed(), 1, NOW)));
    when(orders.findVisibleById(ORDER, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.of(order(ORDER, OrderStatus.PENDING)));

    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal("99.00"), EUR)))
        .isInstanceOf(InvalidCheckoutException.class);
    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal("25.30"), USD)))
        .isInstanceOf(InvalidCheckoutException.class);
    verify(store, never()).save(any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(commands);
  }

  @Test
  void should_reject_start_when_another_saga_exists_for_the_order() {
    givenPendingOrder(ORDER);
    when(store.load(SAGA)).thenReturn(Optional.empty());
    when(store.loadByOrderId(ORDER))
        .thenReturn(Optional.of(new StoredCheckoutSaga(placed(), 1, NOW)));

    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR)))
        .isInstanceOf(InvalidCheckoutException.class);

    verify(store, never()).save(any(), org.mockito.ArgumentMatchers.anyInt());
    verifyNoInteractions(commands);
  }

  @Test
  void should_reject_start_when_order_lines_differ_from_the_existing_saga() {
    givenOrder(ORDER, OrderStatus.PENDING);
    Order differentLines =
        Order.restore(ORDER, CUSTOMER, OrderStatus.PENDING, List.of(new OrderLine(PRODUCT, 5)), 1);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(placed(), 1, NOW)));
    when(orders.findVisibleById(ORDER, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.of(differentLines));

    assertThatThrownBy(() -> service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR)))
        .isInstanceOf(InvalidCheckoutException.class);
  }

  @Test
  @DisplayName("Inicio durable registra un solo paso aceptado")
  void should_publish_single_start_step_when_checkout_is_placed() {
    givenPendingOrder(ORDER);
    givenNoSaga();
    when(store.save(any(), eq(0))).thenReturn(1);

    service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR));

    verify(checkoutEvents)
        .publish(
            argThat(
                events ->
                    events.size() == 1
                        && events.getFirst() instanceof OrderCheckoutProgressed progressed
                        && progressed.step() == CheckoutStep.CHECKOUT_STARTED
                        && progressed.sagaId().equals(SAGA)
                        && progressed.orderId().equals(ORDER)),
            eq(1));
  }

  @Test
  @DisplayName("Inicio repetido no vuelve a registrar pasos")
  void should_not_publish_events_when_start_is_repeated() {
    givenPendingOrder(ORDER);
    when(store.load(SAGA)).thenReturn(Optional.of(new StoredCheckoutSaga(placed(), 1, NOW)));

    service.start(command(SAGA, ORDER, new BigDecimal("25.30"), EUR));

    verifyNoInteractions(checkoutEvents);
  }

  private static Stream<Arguments> existingProgress() {
    CheckoutSaga capturing = placed();
    capturing.on(new CheckoutReply.StockReserved(SAGA), NOW);
    CheckoutSaga completed = placed();
    completed.on(new CheckoutReply.StockReserved(SAGA), NOW);
    completed.on(new CheckoutReply.PaymentCaptured(SAGA), NOW);
    return Stream.of(Arguments.of("activo", capturing), Arguments.of("terminal", completed));
  }

  private static StartCheckoutCommand command(
      UUID sagaId, UUID orderId, BigDecimal total, Currency currency) {
    return new StartCheckoutCommand(sagaId, orderId, total, currency);
  }

  private static CheckoutSaga placed() {
    return CheckoutSaga.place(
        new CheckoutData(
            SAGA, ORDER, List.of(new OrderLine(PRODUCT, 2)), new BigDecimal("25.30"), EUR),
        POLICY,
        NOW);
  }

  private static Order order(UUID id, OrderStatus status) {
    return Order.restore(id, CUSTOMER, status, List.of(new OrderLine(PRODUCT, 2)), 1);
  }

  private void givenPendingOrder(UUID id) {
    givenOrder(id, OrderStatus.PENDING);
  }

  private void givenOrder(UUID id, OrderStatus status) {
    when(orders.findVisibleById(id, OrderReadScope.Global.INSTANCE))
        .thenReturn(Optional.of(order(id, status)));
  }

  private void givenNoSaga() {
    when(store.load(any())).thenReturn(Optional.empty());
    when(store.loadByOrderId(any())).thenReturn(Optional.empty());
  }

  private CheckoutSaga savedSaga() {
    ArgumentCaptor<CheckoutSaga> captor = ArgumentCaptor.forClass(CheckoutSaga.class);
    verify(store).save(captor.capture(), eq(0));
    return captor.getValue();
  }
}
