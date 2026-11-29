package com.codeja.master_acdc.identity.infrastructure.adapters.out.inventory;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ServiceTokenSettingsTest {
  @Test
  @DisplayName("La audiencia de servicio debe ser distinta de la de usuario")
  void should_reject_audience_when_empty_or_equal_to_user_audience() {
    assertThatThrownBy(() -> settings("", Duration.ofMinutes(1)))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> settings("users", Duration.ofMinutes(1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("El token de servicio debe tener duración positiva")
  void should_reject_lifetime_when_not_positive() {
    assertThatThrownBy(() -> settings("catalog-service", Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> settings("catalog-service", Duration.ofSeconds(-1)))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private static ServiceTokenAdapter.Settings settings(String audience, Duration ttl) {
    return new ServiceTokenAdapter.Settings(
        "https://issuer.example", audience, ttl, "kid", "users");
  }
}
