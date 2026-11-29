package com.codeja.master_acdc.payments.infrastructure.adapters.in.security;

import com.codeja.master_acdc.payments.application.port.AuthorizePaymentUseCase;
import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import org.springframework.security.access.prepost.PreAuthorize;

public class AuthorizedPayment implements AuthorizePaymentUseCase {
  private final AuthorizePaymentUseCase delegate;

  public AuthorizedPayment(AuthorizePaymentUseCase delegate) {
    this.delegate = delegate;
  }

  @Override
  @PreAuthorize("hasAuthority('order:confirm-own')")
  public AuthorizationResult authorize(AuthorizationRequest request) {
    return delegate.authorize(request);
  }
}
