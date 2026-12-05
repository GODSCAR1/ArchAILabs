package com.codeja.master_acdc.payments.application.port;

import com.codeja.master_acdc.payments.domain.model.Payment;
import com.codeja.master_acdc.payments.domain.model.PaymentStatus;
import java.util.UUID;

/** Resultado de aplicación del participante: nunca expone el agregado. */
public record PaymentDetail(UUID sagaId, UUID orderId, PaymentStatus status, boolean charged) {
  public static PaymentDetail from(Payment payment) {
    return new PaymentDetail(payment.id(), payment.orderId(), payment.status(), payment.charged());
  }
}
