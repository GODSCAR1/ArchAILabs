package com.codeja.master_acdc.payments.domain.port;

import com.codeja.master_acdc.payments.domain.model.AuthorizationRequest;
import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;

public interface Authorizations {
  AuthorizationResult authorize(AuthorizationRequest request, AuthorizationResult result);
}
