package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.CreateOrderUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetail;
import com.codeja.master_acdc.ordering.application.port.PlaceOrderCommand;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;

/**
 * Limita las creaciones de pedido simultáneas con un semáforo sin cola (ADR 0023): lleno, rechaza
 * al instante sin crear pedido ni reservar stock, y deja libres la mayoría de conexiones del pool.
 */
public class BulkheadCreateOrderUseCase implements CreateOrderUseCase {
  private final CreateOrderUseCase delegate;
  private final Bulkhead bulkhead;

  public BulkheadCreateOrderUseCase(CreateOrderUseCase delegate, Bulkhead bulkhead) {
    this.delegate = delegate;
    this.bulkhead = bulkhead;
  }

  @Override
  public OrderDetail create(PlaceOrderCommand command) {
    try {
      return bulkhead.executeSupplier(() -> delegate.create(command));
    } catch (BulkheadFullException full) {
      throw new CheckoutCapacityExceededException(full);
    }
  }
}
