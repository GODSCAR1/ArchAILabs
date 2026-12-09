package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.GetOrderSupportUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;

/** Autoriza la lectura global antes de tocar la vista. */
public class AuthorizedGetOrderSupportUseCase implements GetOrderSupportUseCase {
  private final GetOrderSupportUseCase delegate;

  public AuthorizedGetOrderSupportUseCase(GetOrderSupportUseCase delegate) {
    this.delegate = delegate;
  }

  @Override
  @PreAuthorize("hasAuthority('order:read-any')")
  public OrderSupportDetail get(UUID id) {
    return delegate.get(id);
  }
}
