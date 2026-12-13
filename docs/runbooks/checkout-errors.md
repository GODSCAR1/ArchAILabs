# Runbook · CheckoutErrorRateHigh

**Qué significa:** durante 2 minutos, más del 5 % de los cobros terminaron en `FAILED` por un motivo técnico (`PAYMENT_TIMEOUT`, `PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED`). Los rechazos del banco (`PAYMENT_DECLINED`) no cuentan. El cliente ve el pedido fallido aunque su `POST /api/orders` respondiera 202.

**Qué mirar primero en `Shop · overview`:**
1. *Negocio › Pagos rechazados por motivo*: qué motivo domina. `PAYMENT_GATEWAY_UNAVAILABLE` apunta al circuito abierto (runbook `payment-gateway-circuit-open.md`); `PAYMENT_TIMEOUT`, a una pasarela lenta o a una cola en el consumidor de pagos.
2. *Dependencias › Llamadas salientes* (payments-service → pasarela): ¿sube la latencia p95 o crecen los resultados que no son `SUCCESS`?
3. *Recursos › Retraso de los consumidores de Kafka* en `payments.checkout-commands`: si el lag crece, los cobros esperan en cola.
4. Una traza real: Jaeger, búsqueda por la etiqueta `order.id` de un pedido fallido, y desde el span el botón de logs en Loki.

**Acciones seguras:** ninguna sobre los datos. La SAGA ya compensa (libera stock y devuelve si hubo cargo). Si la pasarela está caída, esperar a que el circuito se recupere y avisar a negocio. **No** reintentar cobros a mano ni reprocesar la cola: se duplicarían cargos. **No** subir el umbral de la alerta: es zona protegida.
