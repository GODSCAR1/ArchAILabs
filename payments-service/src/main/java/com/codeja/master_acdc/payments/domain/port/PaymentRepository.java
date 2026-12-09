package com.codeja.master_acdc.payments.domain.port;

import com.codeja.master_acdc.payments.domain.model.Payment;

/** Puerto de salida para el pago durable de una saga. */
public interface PaymentRepository {
  /**
   * Inserta el candidato si falta y devuelve la fila bloqueada de la saga. El bloqueo serializa
   * comandos concurrentes de la misma saga.
   */
  Payment saveWithLock(Payment candidate);

  void save(Payment payment);
}
