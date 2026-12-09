# PERSONA — cambios exactos de docs/events.md

Aplicar sobre `docs/events.md`; el resto del documento permanece intacto.

## Sustituciones

1. En la fila de `ordering.order-events`, sustituir `siete tipos de esta versión` por `ocho tipos de esta versión`.
2. Tras la fila OrderRejected de «Tipos y archivos», añadir:

```markdown
| OrderCheckoutProgressed | `order-checkout-progressed.v1.schema.json` | `order-checkout-progressed.v1.example.json` |
```

3. Sustituir el párrafo que empieza «El sobre requiere» por:

```markdown
El sobre requiere `eventId`, `type`, `version`, `occurredAt`, `orderId`, `aggregateVersion` y
`payload`. `version` es la versión del contrato y siempre vale 1. En los siete tipos de ciclo de
vida, `aggregateVersion` identifica la transición del pedido, no un offset: creación = 1 y
transiciones > 1. En `OrderCheckoutProgressed`, `aggregateVersion` observa la versión actual del
pedido antes de aplicar efectos locales y no la incrementa; el progreso se ordena por
`payload.sagaVersion` y `payload.stepIndex`. No se cambia la forma de ningún contrato publicado.
```

4. En la descripción del relay, sustituir el párrafo que comienza «`OutboxKafkaRelay` reclama» por:

```markdown
`OutboxKafkaRelay` reclama pendientes con `message IS NOT NULL AND published_at IS NULL` usando
`FOR UPDATE SKIP LOCKED`. No adelanta un registro pendiente anterior del mismo pedido según el
par `(aggregate_version, id)`, incluidas dos entradas de igual versión observada. Envía con clave
`orderId` y espera confirmación antes de marcar publicado en la misma transacción. Una fila con
`message` nulo no es pendiente ni bloquea versiones posteriores. Las operaciones del mismo
coordinador se serializan al guardar su versión; no se usa el id del outbox como reloj global.
```

5. Cambiar `Traducción explícita de los siete tipos anteriores; necesaria para` por `Traducción explícita de los siete tipos de ciclo de vida; necesaria para` en la tabla de correspondencia.
6. Sustituir la fila de detalle del rechazo por:

```markdown
| Detalle | Estado REJECTED e historial con occurredAt; conserva sagaId y reason versionados para soporte y rejectionReason en el detalle público. |
```

7. Sustituir el párrafo que comienza «Los cuatro consumidores están desplegados» por:

```markdown
Los cuatro consumidores aceptan OrderRejected. Su productor está activo: ordering-service lo emite
al aplicar un rechazo local desde PENDING, con sagaId y motivo original. Detalle conserva el motivo
sin cambiar su snapshot; resumen y ventas no lo exponen. Los consumidores compatibles con
OrderCheckoutProgressed se despliegan antes de habilitar su productor. El detalle interpreta ese
tipo; resumen, ventas diarias y ventas de Catálogo lo ignoran sin cambiar sus vistas ni ir al DLT.
```

## Sección completa a insertar antes de «Evolución»

```markdown
## Progreso de compra en el historial del pedido

`OrderCheckoutProgressed` v1 es un evento de Pedidos, no una copia de las respuestas del canal
operativo. Conserva orderId como clave. Lo crea CheckoutSaga al aceptar una decisión y se registra
en outbox_event en la misma transacción que su versión, los efectos locales y comandos remotos.
No se publica directamente ni mediante un listener after-commit. El relay y su entrega al menos
una vez son los mismos del resto del historial. Cada fila conserva eventId y occurredAt al reenviar.

| Campo del payload | Contenido |
|---|---|
| sagaId | UUID de la compra; puede diferir de orderId para el caso de uso interno |
| sagaVersion | entero 1..2147483647 confirmado al guardar la SAGA; independiente de Order |
| stepIndex | 0 o 1; orden de los hechos de esa operación |
| step | uno de los catorce valores de la tabla siguiente |
| state | estado posterior a la decisión completa |
| retries | entero 0..3 del paso de compensación; cero fuera de compensación |
| reason | obligatorio en REFUNDING_PAYMENT, RELEASING_STOCK, COMPENSATION_STUCK y FAILED; ausente en los otros |
| compensationStep | REFUND_PAYMENT o RELEASE_STOCK, obligatorio durante compensación o atasco; ausente en otros estados |
| deadline | instante con zona obligatorio en estados en espera; ausente en COMPLETED, FAILED y COMPENSATION_STUCK |

Los estados son RESERVING_STOCK, CAPTURING_PAYMENT, COMPLETED, REFUNDING_PAYMENT,
RELEASING_STOCK, COMPENSATION_STUCK y FAILED. Los motivos son INSUFFICIENT_STOCK, UNKNOWN_PRODUCT,
PAYMENT_DECLINED, INVENTORY_TIMEOUT y PAYMENT_TIMEOUT; no RESERVATION_CANCELLED.
REFUNDING_PAYMENT conserva motivo PAYMENT_TIMEOUT y paso REFUND_PAYMENT; RELEASING_STOCK conserva
paso RELEASE_STOCK. COMPENSATION_STUCK conserva retries=3. No se envía null en campos opcionales.
El contrato admite campos adicionales, pero el productor no incorpora PII, líneas, importes,
tokens ni texto remoto.

| Causa aceptada | Pasos en orden | Estado posterior |
|---|---|---|
| Inicio | CHECKOUT_STARTED | RESERVING_STOCK |
| Reserva aceptada | STOCK_RESERVED | CAPTURING_PAYMENT |
| Reserva rechazada | STOCK_REJECTED | FAILED |
| Cobro aceptado | PAYMENT_CAPTURED | COMPLETED |
| Cobro rechazado | PAYMENT_DECLINED, RELEASE_STARTED | RELEASING_STOCK |
| Vence reserva | INVENTORY_TIMEOUT, RELEASE_STARTED | RELEASING_STOCK |
| Vence cobro | PAYMENT_TIMEOUT, REFUND_STARTED | REFUNDING_PAYMENT |
| Anulación confirmada | PAYMENT_REFUNDED, RELEASE_STARTED | RELEASING_STOCK |
| Liberación confirmada | STOCK_RELEASED | FAILED |
| Vence compensación con presupuesto | COMPENSATION_RETRIED | Mismo estado de compensación |
| Agotamiento | COMPENSATION_STUCK | COMPENSATION_STUCK |
| Relanzamiento administrativo | COMPENSATION_RELAUNCHED, REFUND_STARTED o RELEASE_STARTED | Paso conservado reactivado |

Todos los hechos de una operación conservan la misma sagaVersion, fecha y estado posterior. Por
ejemplo, PAYMENT_DECLINED y RELEASE_STARTED no inventan un estado intermedio del coordinador.
Un timeout expresa incertidumbre, no una respuesta del participante. Un envío o reintento de
compensación no demuestra que haya terminado.

Una respuesta ignorada por estado, un inicio repetido compatible o un timeout no elegible no añade
historia ni consume una versión por no-op. La anulación idempotente que ya prevé el dominio ante
un PaymentCaptured tardío se conserva, sin registrar un avance PAYMENT_CAPTURED aceptado cuando el
snapshot no cambia. No se introduce deduplicación de recepciones por identidad de mensaje.

El detalle añade eventHistory por eventId y mantiene checkout por sagaVersion/stepIndex, sin
modificar su estado o versión de pedido por este tipo. Un evento antiguo completa la historia y
no retrocede el progreso. El rechazo conserva su motivo asociado a la versión del pedido.
GET /api/orders/{id}/support lee únicamente esa vista y devuelve su último progreso proyectado,
no una lectura transaccional de checkout_saga. Exige order:read-any.
POST /api/orders/{id}/checkout/compensation-retry exige order:retry-compensation (solo ADMIN),
llama al relanzamiento del dominio y responde 202 tras confirmar la operación durable.

PENDING sigue significando procesando, PAID confirmado y REJECTED rechazado. El detalle público
añade rejectionReason solo en REJECTED si está disponible; no expone identidad ni estados de SAGA.
Las entradas legadas sin metadatos de integración se identifican como tales, sin reconstruir pasos
que nunca se guardaron. saga=null en soporte significa que no hay progreso proyectado; no prueba
que nunca existió una compra. No se completa el GET consultando datos de escritura.
```
