package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutCommand;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutData;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotFoundException;
import com.codeja.master_acdc.ordering.domain.model.Order;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Inicio idempotente de una compra sobre un pedido PENDING, sin precios ni reserva síncrona. */
public final class StartCheckoutService implements StartCheckoutUseCase {
  private static final BigDecimal MAX_TOTAL = new BigDecimal("99999999999999999.99");
  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

  private final CheckoutSagaStore store;
  private final EnqueueCheckoutCommands commands;
  private final OrderRepository orders;
  private final CheckoutContext context;
  private final PublishCheckoutEvents checkoutEvents;

  public StartCheckoutService(
      CheckoutSagaStore store,
      EnqueueCheckoutCommands commands,
      OrderRepository orders,
      CheckoutContext context,
      PublishCheckoutEvents checkoutEvents) {
    this.store = store;
    this.commands = commands;
    this.orders = orders;
    this.context = context;
    this.checkoutEvents = checkoutEvents;
  }

  @Override
  public CheckoutDetail start(StartCheckoutCommand command) {
    validate(command);
    Order order = loadOrder(command.orderId());
    Optional<StoredCheckoutSaga> existing = store.load(command.sagaId());
    if (existing.isPresent()) {
      return repeat(existing.orElseThrow(), command, order);
    }
    if (store.loadByOrderId(command.orderId()).isPresent()) {
      throw conflict();
    }
    if (order.status() != OrderStatus.PENDING) {
      throw new OrderNotConfirmableException(order.id());
    }
    return place(command, order);
  }

  private CheckoutDetail repeat(
      StoredCheckoutSaga stored, StartCheckoutCommand command, Order order) {
    CheckoutSaga saga = stored.saga();
    if (!sameIdentity(saga, command, order)) {
      throw conflict();
    }
    return detail(saga);
  }

  private CheckoutDetail place(StartCheckoutCommand command, Order order) {
    CheckoutData data =
        new CheckoutData(
            command.sagaId(), order.id(), order.lines(), command.total(), command.currency());
    CheckoutSaga saga = CheckoutSaga.place(data, context.policy(), context.clock().instant());
    int version = store.save(saga, 0);
    publishEvents(saga, version);
    commands.enqueue(saga.pullCommands());
    return detail(saga);
  }

  private void publishEvents(CheckoutSaga saga, int version) {
    var events = saga.pullEvents();
    if (!events.isEmpty()) {
      checkoutEvents.publish(events, version);
    }
  }

  private static boolean sameIdentity(
      CheckoutSaga saga, StartCheckoutCommand command, Order order) {
    return saga.orderId().equals(command.orderId())
        && saga.total().compareTo(command.total()) == 0
        && saga.currency().equals(command.currency())
        && Set.copyOf(saga.lines()).equals(Set.copyOf(order.lines()));
  }

  private Order loadOrder(UUID orderId) {
    return orders
        .findVisibleById(orderId, OrderReadScope.Global.INSTANCE)
        .orElseThrow(() -> new OrderNotFoundException(orderId));
  }

  private static CheckoutDetail detail(CheckoutSaga saga) {
    return new CheckoutDetail(saga.sagaId(), saga.orderId(), saga.snapshot().progress());
  }

  private static void validate(StartCheckoutCommand command) {
    if (command == null
        || command.sagaId() == null
        || command.orderId() == null
        || command.total() == null
        || command.currency() == null) {
      throw new InvalidCheckoutException("checkout start data is required");
    }
    validateTotal(command.total());
    if (!CURRENCY.matcher(command.currency().getCurrencyCode()).matches()) {
      throw new InvalidCheckoutException("currency is outside the contract");
    }
  }

  /** Comprobación exacta: no redondea y admite ceros decimales adicionales como 25.3000. */
  private static void validateTotal(BigDecimal total) {
    if (total.signum() < 0
        || total.compareTo(MAX_TOTAL) > 0
        || total.remainder(CENT).signum() != 0) {
      throw new InvalidCheckoutException("total is outside the contract");
    }
  }

  private static InvalidCheckoutException conflict() {
    return new InvalidCheckoutException("checkout start conflicts with the existing saga");
  }
}
