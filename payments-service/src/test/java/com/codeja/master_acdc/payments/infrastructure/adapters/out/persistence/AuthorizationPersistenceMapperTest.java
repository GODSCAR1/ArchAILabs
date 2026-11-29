package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.codeja.master_acdc.payments.domain.model.AuthorizationResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AuthorizationPersistenceMapperTest {
  @Test
  @DisplayName("La autorización recuperada conserva el resultado")
  void should_return_result_when_mapping_persisted_authorization() {
    var entity = mock(AuthorizationEntity.class);
    when(entity.result()).thenReturn("AUTHORIZED");
    assertThat(AuthorizationPersistenceMapper.result(entity))
        .isEqualTo(AuthorizationResult.AUTHORIZED);
  }
}
