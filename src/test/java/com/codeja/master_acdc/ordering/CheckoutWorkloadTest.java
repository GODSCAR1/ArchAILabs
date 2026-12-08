package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.CheckoutWorkload.Scenario;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CheckoutWorkloadTest {

  @Test
  @DisplayName("Una semilla reproduce el plan de cien compras")
  void should_reproduce_the_plan_when_the_same_seed_is_used() {
    List<Scenario> first = CheckoutWorkload.fromProperty("2209").plan();
    List<Scenario> repeated = CheckoutWorkload.fromProperty("2209").plan();

    assertThat(first).hasSize(100).isEqualTo(repeated);
    for (Scenario scenario : Scenario.values()) {
      assertThat(first.stream().filter(scenario::equals).count()).isEqualTo(20);
    }
  }

  @Test
  @DisplayName("Sin propiedad se usa la semilla 2209")
  void should_use_the_default_seed_when_the_property_is_absent() {
    assertThat(CheckoutWorkload.fromProperty(null).seed()).isEqualTo(CheckoutWorkload.DEFAULT_SEED);
    assertThat(CheckoutWorkload.fromProperty(null).plan())
        .isEqualTo(CheckoutWorkload.fromProperty("2209").plan());
  }

  @Test
  @DisplayName("Una semilla inválida falla antes de crear pedidos")
  void should_reject_the_seed_when_the_property_is_not_an_integer() {
    assertThatThrownBy(() -> CheckoutWorkload.fromProperty("no-es-una-semilla"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining(CheckoutWorkload.SEED_PROPERTY);
  }

  @Test
  @DisplayName("Otra semilla cambia el orden pero no la distribución")
  void should_change_the_order_when_another_seed_is_used() {
    List<Scenario> first = CheckoutWorkload.fromProperty("2209").plan();
    List<Scenario> other = CheckoutWorkload.fromProperty("2210").plan();

    assertThat(other).hasSize(100).isNotEqualTo(first);
    for (Scenario scenario : Scenario.values()) {
      assertThat(other.stream().filter(scenario::equals).count()).isEqualTo(20);
    }
  }
}
