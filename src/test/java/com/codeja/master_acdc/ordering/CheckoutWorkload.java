package com.codeja.master_acdc.ordering;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * Carga reproducible de cien compras: veinte de cada camino barajadas con una semilla. Solo decide
 * la carga; nunca tokens, secretos ni nonces.
 */
final class CheckoutWorkload {
  static final String SEED_PROPERTY = "checkout.failure.seed";
  static final long DEFAULT_SEED = 2209L;
  static final int PER_SCENARIO = 20;

  enum Scenario {
    COMPLETED,
    INSUFFICIENT_STOCK,
    PAYMENT_DECLINED,
    INVENTORY_TIMEOUT,
    PAYMENT_TIMEOUT
  }

  private final long seed;
  private final List<Scenario> plan;

  private CheckoutWorkload(long seed) {
    this.seed = seed;
    this.plan = plan(seed);
  }

  static CheckoutWorkload fromProperty(String rawSeed) {
    return new CheckoutWorkload(seed(rawSeed));
  }

  static long seed(String rawSeed) {
    if (rawSeed == null || rawSeed.isBlank()) {
      return DEFAULT_SEED;
    }
    try {
      return Long.parseLong(rawSeed.trim());
    } catch (NumberFormatException failure) {
      throw new IllegalArgumentException(
          SEED_PROPERTY + " debe ser un entero (long), no '" + rawSeed + "'", failure);
    }
  }

  long seed() {
    return seed;
  }

  List<Scenario> plan() {
    return plan;
  }

  private static List<Scenario> plan(long seed) {
    List<Scenario> cases = new ArrayList<>(Scenario.values().length * PER_SCENARIO);
    for (Scenario scenario : Scenario.values()) {
      for (int copy = 0; copy < PER_SCENARIO; copy++) {
        cases.add(scenario);
      }
    }
    Collections.shuffle(cases, new Random(seed));
    return List.copyOf(cases);
  }
}
