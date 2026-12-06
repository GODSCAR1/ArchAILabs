package com.codeja.master_acdc.ordering.domain.model;

import com.codeja.master_acdc.ordering.domain.checkout.OrderRejection;
import com.codeja.master_acdc.ordering.domain.event.OrderCancelled;
import com.codeja.master_acdc.ordering.domain.event.OrderConfirmed;
import com.codeja.master_acdc.ordering.domain.event.OrderEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentAbandoned;
import com.codeja.master_acdc.ordering.domain.event.OrderPaymentStarted;
import com.codeja.master_acdc.ordering.domain.event.OrderPlaced;
import com.codeja.master_acdc.ordering.domain.event.OrderRefunded;
import com.codeja.master_acdc.ordering.domain.event.OrderRejected;
import com.codeja.master_acdc.ordering.domain.exception.DuplicateProductException;
import com.codeja.master_acdc.ordering.domain.exception.EmptyOrderException;
import com.codeja.master_acdc.ordering.domain.exception.InvalidOrderException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotCancellableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotConfirmableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRefundableException;
import com.codeja.master_acdc.ordering.domain.exception.OrderNotRejectableException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Pedido de un cliente: nace en estado PENDING con una o más líneas sin producto repetido. */
public final class Order {
  private final UUID id;
  private final UUID customerId;
  private OrderStatus status;
  private int version;
  private final List<OrderLine> lines;
  private final List<OrderEvent> events = new ArrayList<>();

  private Order(UUID id, UUID customerId, OrderStatus status, List<OrderLine> lines, int version) {
    if (version < 1) {
      throw new InvalidOrderException("order version must be positive");
    }
    this.id = Objects.requireNonNull(id, "order id is required");
    this.customerId = Objects.requireNonNull(customerId, "customer id is required");
    this.status = Objects.requireNonNull(status, "order status is required");
    this.lines = List.copyOf(lines);
    this.version = version;
  }

  public static Order place(
      @Nullable UUID customerId, @Nullable List<OrderLine> lines, OrderCreation creation) {
    validatePlacement(customerId, lines);
    if (customerId == null || lines == null) {
      throw new InvalidOrderException("validated order data is required");
    }
    Order order = new Order(UUID.randomUUID(), customerId, OrderStatus.PENDING, lines, 1);
    order.events.add(new OrderPlaced(order.id, customerId, 1, creation, order.lines));
    return order;
  }

  public static void validatePlacement(@Nullable UUID customerId, @Nullable List<OrderLine> lines) {
    if (customerId == null) {
      throw new InvalidOrderException("customer id must not be null");
    }
    if (lines == null || lines.isEmpty()) {
      throw new EmptyOrderException();
    }
    Set<UUID> seenProducts = new HashSet<>();
    for (OrderLine line : lines) {
      if (!seenProducts.add(line.productId())) {
        throw new DuplicateProductException(line.productId());
      }
    }
  }

  public static Order restore(
      UUID id, UUID customerId, OrderStatus status, List<OrderLine> lines, int version) {
    return new Order(id, customerId, status, lines, version);
  }

  public int version() {
    return version;
  }

  public UUID id() {
    return id;
  }

  public UUID customerId() {
    return customerId;
  }

  public OrderStatus status() {
    return status;
  }

  public List<OrderLine> lines() {
    return lines;
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return this == other || (other instanceof Order order && id.equals(order.id));
  }

  @Override
  public int hashCode() {
    return id.hashCode();
  }

  public void cancel(Instant occurredAt) {
    if (status != OrderStatus.PENDING && status != OrderStatus.PAID) {
      throw new OrderNotCancellableException(id, status);
    }
    OrderStatus previous = status;
    transitionTo(OrderStatus.CANCELLED);
    events.add(new OrderCancelled(id, lines, version, occurredAt, previous));
  }

  public void refund(Instant occurredAt) {
    if (status != OrderStatus.PAID && status != OrderStatus.SHIPPED) {
      throw new OrderNotRefundableException(id);
    }
    OrderStatus previous = status;
    transitionTo(OrderStatus.REFUNDED);
    events.add(new OrderRefunded(id, lines, version, occurredAt, previous));
  }

  public void confirm(Instant occurredAt) {
    validateConfirmation();
    transitionTo(OrderStatus.PAYING);
    events.add(new OrderPaymentStarted(id, version, occurredAt));
  }

  public void validateConfirmation() {
    if (status != OrderStatus.PENDING) {
      throw new OrderNotConfirmableException(id);
    }
  }

  public void registerPayment(Instant occurredAt, BigDecimal fixedAmount) {
    if (status != OrderStatus.PAYING) {
      throw new OrderNotConfirmableException(id);
    }
    transitionTo(OrderStatus.PAID);
    events.add(
        new OrderConfirmed(
            id,
            lines,
            version,
            occurredAt,
            new OrderConfirmation(fixedAmount, OrderStatus.PAYING)));
  }

  /** Confirmación directa desde PENDING, con el importe fijado por la compra orquestada. */
  public void confirmCheckout(Instant occurredAt, BigDecimal fixedAmount) {
    if (status != OrderStatus.PENDING) {
      throw new OrderNotConfirmableException(id);
    }
    transitionTo(OrderStatus.PAID);
    events.add(
        new OrderConfirmed(
            id,
            lines,
            version,
            occurredAt,
            new OrderConfirmation(fixedAmount, OrderStatus.PENDING)));
  }

  /** Rechazo local desde PENDING; el motivo e identidad viven en la compra. */
  public void rejectCheckout(Instant occurredAt, OrderRejection rejection) {
    if (status != OrderStatus.PENDING) {
      throw new OrderNotRejectableException(id);
    }
    transitionTo(OrderStatus.REJECTED);
    events.add(new OrderRejected(id, lines, version, occurredAt, rejection));
  }

  public void abandonPayment(Instant occurredAt) {
    if (status != OrderStatus.PAYING) {
      throw new OrderNotConfirmableException(id);
    }
    transitionTo(OrderStatus.PENDING);
    events.add(new OrderPaymentAbandoned(id, version, occurredAt));
  }

  private void transitionTo(OrderStatus next) {
    version = Math.incrementExact(version);
    status = next;
  }

  public List<OrderEvent> pullEvents() {
    List<OrderEvent> result = List.copyOf(events);
    events.clear();
    return result;
  }
}
