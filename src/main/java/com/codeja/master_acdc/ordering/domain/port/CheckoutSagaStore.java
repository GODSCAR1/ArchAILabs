package com.codeja.master_acdc.ordering.domain.port;

import com.codeja.master_acdc.ordering.domain.checkout.CheckoutSaga;
import com.codeja.master_acdc.ordering.domain.checkout.StoredCheckoutSaga;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Puerto de salida para conservar el progreso durable de una compra. */
public interface CheckoutSagaStore {

  Optional<StoredCheckoutSaga> load(UUID sagaId);

  /** Compra de un pedido, para detectar el conflicto de identidad al iniciar. */
  Optional<StoredCheckoutSaga> loadByOrderId(UUID orderId);

  /** Identificadores con plazo anterior o igual a {@code now}, acotados y ordenados por plazo. */
  List<UUID> findOverdue(Instant now, int limit);

  /**
   * Reclama y carga una compra vencida; vacío si no existe, ya no vence o otra transacción la tiene
   * reclamada.
   */
  Optional<StoredCheckoutSaga> loadOverdue(UUID sagaId, Instant now);

  /**
   * Inserta cuando {@code expectedVersion} es cero y actualiza el progreso con CAS en el resto.
   * Devuelve la versión confirmada o lanza {@code ObjectOptimisticLockingFailureException}.
   */
  int save(CheckoutSaga saga, int expectedVersion);
}
