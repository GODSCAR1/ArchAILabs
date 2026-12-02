package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.GetOrderDetailUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderDetailWithNames;
import com.codeja.master_acdc.ordering.domain.model.OrderReadScope;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;

public class AuthorizedGetOrderDetailUseCase implements GetOrderDetailUseCase {
  private final GetOrderDetailUseCase delegate;
  private final OrderActorResolver actor;

  public AuthorizedGetOrderDetailUseCase(GetOrderDetailUseCase delegate, OrderActorResolver actor) {
    this.delegate = delegate;
    this.actor = actor;
  }

  @Override
  @PreAuthorize("hasAnyAuthority('order:read-own','order:read-any')")
  public OrderDetailWithNames get(UUID orderId, OrderReadScope ignoredScope, String minVersion) {
    return delegate.get(orderId, actor.readingScope(), minVersion);
  }
}
