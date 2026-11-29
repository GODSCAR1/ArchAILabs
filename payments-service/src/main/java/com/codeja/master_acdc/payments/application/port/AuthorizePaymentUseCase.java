package com.codeja.master_acdc.payments.application.port;

import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;

public interface AuthorizePaymentUseCase {
  AuthorizationResult authorize(AuthorizationRequest request);
}
