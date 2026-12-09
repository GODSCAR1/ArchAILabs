package com.codeja.master_acdc.ordering.domain.checkout;

import com.codeja.master_acdc.ordering.domain.exception.InvalidCheckoutException;
import java.time.Duration;

/** Plazos recibidos como política del checkout. */
public record CheckoutPolicy(
    Duration reservationTimeout,
    Duration paymentTimeout,
    Duration refundTimeout,
    Duration releaseTimeout,
    Duration invoiceTimeout) {

  public CheckoutPolicy {
    requirePositive(reservationTimeout, "reservation timeout");
    requirePositive(paymentTimeout, "payment timeout");
    requirePositive(refundTimeout, "refund timeout");
    requirePositive(releaseTimeout, "release timeout");
    requirePositive(invoiceTimeout, "invoice timeout");
  }

  private static void requirePositive(Duration duration, String name) {
    if (duration == null || duration.isZero() || duration.isNegative()) {
      throw new InvalidCheckoutException(name + " must be positive");
    }
  }
}
