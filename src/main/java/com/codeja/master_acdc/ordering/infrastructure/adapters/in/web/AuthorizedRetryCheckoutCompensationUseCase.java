package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import com.codeja.master_acdc.ordering.application.port.CheckoutDetail;
import com.codeja.master_acdc.ordering.application.port.RetryCheckoutCompensationUseCase;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;

/** Exige el permiso específico antes de cargar la compra. */
public class AuthorizedRetryCheckoutCompensationUseCase
    implements RetryCheckoutCompensationUseCase {
  private final RetryCheckoutCompensationUseCase delegate;

  public AuthorizedRetryCheckoutCompensationUseCase(RetryCheckoutCompensationUseCase delegate) {
    this.delegate = delegate;
  }

  @Override
  @PreAuthorize("hasAuthority('order:retry-compensation')")
  public CheckoutDetail retry(UUID orderId) {
    return delegate.retry(orderId);
  }
}
