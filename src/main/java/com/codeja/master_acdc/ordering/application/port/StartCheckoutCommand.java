package com.codeja.master_acdc.ordering.application.port;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.UUID;

/** Solicitud de inicio de una compra sobre un pedido existente. */
public record StartCheckoutCommand(
    UUID sagaId, UUID orderId, BigDecimal total, Currency currency) {}
