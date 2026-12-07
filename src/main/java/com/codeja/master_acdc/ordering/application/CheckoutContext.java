package com.codeja.master_acdc.ordering.application;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import java.time.Clock;
import java.util.Objects;

/** Política y reloj con los que arranca una compra; agrupa parámetros del caso de uso. */
public record CheckoutContext(CheckoutPolicy policy, Clock clock) {
  public CheckoutContext {
    Objects.requireNonNull(policy, "Checkout policy is required");
    Objects.requireNonNull(clock, "Clock is required");
  }
}
