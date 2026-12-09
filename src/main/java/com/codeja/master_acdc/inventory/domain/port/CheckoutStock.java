package com.codeja.master_acdc.inventory.domain.port;

import com.codeja.master_acdc.inventory.domain.model.StockBalance;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/** Puerto de salida para reservar y devolver saldos de checkout por lote. */
public interface CheckoutStock {

  /**
   * Carga con bloqueo los saldos existentes del lote. Los productos sin registro no aparecen en el
   * mapa: el dominio los distingue de una insuficiencia.
   */
  Map<UUID, StockBalance> findForUpdate(Collection<UUID> productIds);

  /** Persiste los balances cambiados y registra sus eventos de saldo en lote. */
  void saveAll(Collection<StockBalance> balances);
}
