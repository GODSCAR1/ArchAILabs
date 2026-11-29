package com.codeja.master_acdc.ordering.infrastructure.adapters.out.payment;

final class PaymentDeclinedResponse extends RuntimeException {
  private final int status;
  private final String type;

  PaymentDeclinedResponse(int status, String type) {
    this.status = status;
    this.type = type;
  }

  int status() {
    return status;
  }

  String type() {
    return type;
  }
}
