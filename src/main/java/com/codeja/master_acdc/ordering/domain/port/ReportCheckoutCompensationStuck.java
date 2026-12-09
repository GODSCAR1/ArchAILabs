package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.checkout.CompensationStuck;

/** Puerto de salida para diagnosticar una compensación que agotó sus reintentos. */
public interface ReportCheckoutCompensationStuck {

  void report(CompensationStuck stuck);
}
