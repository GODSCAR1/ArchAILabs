package com.codeja.master_acdc.payments.application.port;

/**
 * Primer tramo de la captura: el pago queda en captura en curso y se decide si hay que salir a la
 * pasarela. Un pago ya resuelto repite su respuesta y no vuelve a llamarla.
 */
public record CaptureStart(PaymentDetail detail, boolean needsGateway) {}
