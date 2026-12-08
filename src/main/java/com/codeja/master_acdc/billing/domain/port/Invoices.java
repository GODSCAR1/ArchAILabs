package com.codeja.master_acdc.billing.domain.port;

import com.codeja.master_acdc.billing.domain.model.Invoice;
import java.util.Optional;
import java.util.UUID;

/** Puerto de salida de las facturas simuladas. */
public interface Invoices {

  /**
   * Carga la factura de una compra con el bloqueo que serializa su acceso, incluso cuando aún no
   * existe fila. Abandona con una excepción de infraestructura si no consigue el bloqueo a tiempo.
   */
  Optional<Invoice> findForUpdate(UUID sagaId);

  /** Persiste la factura; nunca sobrescribe una identidad ajena. */
  void save(Invoice invoice);
}
