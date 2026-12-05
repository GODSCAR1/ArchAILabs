package com.codeja.master_acdc.payments.domain.model;

/** Resultado que la pasarela simulada devuelve a una captura. */
public enum CaptureOutcome {
  APPROVED,
  DECLINED,
  NO_RESPONSE,
  CAPTURED_NO_RESPONSE
}
