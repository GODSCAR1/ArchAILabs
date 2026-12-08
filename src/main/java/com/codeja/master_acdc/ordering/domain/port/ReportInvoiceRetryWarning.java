package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.checkout.InvoiceRetryWarning;

/** Puerto de salida para avisar de los reintentos de factura tras confirmar la transacción. */
public interface ReportInvoiceRetryWarning {

  void report(InvoiceRetryWarning warning);
}
