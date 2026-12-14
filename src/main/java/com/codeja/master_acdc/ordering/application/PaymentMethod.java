package com.codeja.master_acdc.ordering.application;

/** Métodos de pago que exporta la API; el literal es el valor de la etiqueta de métricas. */
public enum PaymentMethod {
  CARD("card");

  private final String label;

  PaymentMethod(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
