package com.codeja.master_acdc.payments.application;

import com.codeja.master_acdc.payments.application.port.AuthorizePaymentUseCase;
import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import com.codeja.master_acdc.payments.domain.port.Authorizations;
import java.math.BigDecimal;

public final class AuthorizePaymentService implements AuthorizePaymentUseCase {
  private final Authorizations authorizations;
  private final BigDecimal maximum;

  public AuthorizePaymentService(Authorizations authorizations, BigDecimal maximum) {
    this.authorizations = authorizations;
    this.maximum = maximum;
  }

  @Override
  public AuthorizationResult authorize(AuthorizationRequest request) {
    AuthorizationResult result =
        request.amount().compareTo(maximum) > 0
            ? AuthorizationResult.DECLINED
            : AuthorizationResult.AUTHORIZED;
    return authorizations.authorize(request, result);
  }
}
