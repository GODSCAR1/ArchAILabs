package com.codeja.master_acdc.payments.domain.model;

/** Resultado que la pasarela externa devuelve a una captura. */
public enum CaptureOutcome {
  APPROVED,
  DECLINED,
  NO_RESPONSE,
  CAPTURED_NO_RESPONSE,
  GATEWAY_UNAVAILABLE,
  CAPACITY_EXCEEDED
}
