package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;

final class AuthorizationPersistenceMapper {
  private AuthorizationPersistenceMapper() {}

  static AuthorizationResult result(AuthorizationEntity entity) {
    return AuthorizationResult.valueOf(entity.result());
  }
}
