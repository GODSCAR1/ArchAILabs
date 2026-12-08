package com.codeja.master_acdc.billing.domain.event;

import java.util.UUID;

/**
 * Respuesta de negocio de Facturación. El adaptador de persistencia la convierte en el sobre
 * contractual InvoiceIssued v1.
 */
public sealed interface InvoiceEvent permits InvoiceIssued {

  UUID sagaId();
}
