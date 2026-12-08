# Design

## Context

Véase `proposal.md` (Why) y las decisiones aprobadas en `person/decisions.md` del change archivado `2026-12-08-add-billing-participant` (D1–D7), recogidas en ADR 0021 y 0022. Este change activa el paso final de la SAGA, ya preparado en la entrega anterior: el participante `billing` está instalado (V20, contratos `issue-invoice.v1`/`invoice-issued.v1`/`order-checkout-progressed.v2`, lectores v1/v2), pero el orquestador aún no produce `IssueInvoice` ni interpreta `InvoiceIssued`.

Puntos observados que condicionan el diseño:

- `CheckoutSaga` (dominio puro) ya tiene `CheckoutState`, `CheckoutPolicy` (cuatro plazos), `CheckoutCommand` sellado (siete variantes, dos locales) y `CheckoutProgress` con `retries` acotado a 3 en `validateCoherence`.
- `CheckoutPolicy` es un record de cuatro plazos; `CheckoutCommand` es `sealed` con `AlertCompensationStuck` como comando local que la aplicación registra como ERROR tras commit.
- V19 restringe `checkout_saga.state` (siete estados), `retries` (0..3) y `checkout_command_outbox.topic` (inventory, payments). V20 solo crea las tablas de Facturación.
- `CheckoutSupport.settleCheckout` drena únicamente `checkoutRelay` e `inventoryRelay`; no drena el relay de Facturación.
- `OrderCheckoutProgressed` se emite como `order.checkout-progressed.v1`; el esquema v2 ya publicado admite `ISSUING_INVOICE` y los pasos `INVOICE_REQUESTED`/`INVOICE_RETRY_WARNING`/`INVOICE_ISSUED`, con `retries` hasta 2147483647 solo en emisión.

## Goals / Non-Goals

**Goals:** activar el paso reintentable de factura en el dominio, persistencia, transporte y progreso, con tests de transición primero (en rojo) y las invariantes de factura del paso 9 ampliadas, sin cambiar el pivote ni las compensaciones.

**Non-Goals:** factura fiscal o rectificativa; bloqueo del reembolso de un PAID con factura pendiente; endpoint nuevo; cambios en el detalle del cliente, autoridades o `api/openapi.yaml`; cambios en `handle-stock-shortage-after-payment`; edición de V19/V20.

## Decisions

### 1. Dominio: ISSUING_INVOICE como estado de espera reintentable

`CheckoutState` gana `ISSUING_INVOICE`; `CheckoutStep` gana `INVOICE_REQUESTED`, `INVOICE_RETRY_WARNING` e `INVOICE_ISSUED`. Transiciones:

- `PaymentCaptured` en CAPTURING_PAYMENT → `ISSUING_INVOICE` con `ConfirmOrder` (local) e `IssueInvoice(sagaId, orderId, total, currency)`, plazo `invoiceTimeout` (30 s) y retries 0, en una sola transición. `IssueInvoice` es un comando remoto nuevo del sobre sellado.
- `InvoiceIssued` en ISSUING_INVOICE → `COMPLETED` (terminal), limpiando plazo y conservando contador. `CheckoutReply` gana la variante `InvoiceIssued`; duplicados/tardíos/fuera de estado se ignoran por los guards existentes.
- Timeout en ISSUING_INVOICE → reenvío de `IssueInvoice` con el mismo sagaId y eventId nuevo, retries+1 saturado en `Integer.MAX_VALUE` y plazo renovado desde el instante de procesamiento. Sin agotamiento ni estado atascado.

Alternativas descartadas: retrasar el estado PAID hasta la factura (contradice ADR 0022 §5); confirmar COMPLETED antes de facturar (contradice el orden del pivote y D5); reintentar por mensaje de progreso (acopla historia y reintento).

### 2. Aviso local análogo a AlertCompensationStuck

Al cruzar de retries 2 → 3 en ISSUING_INVOICE, el dominio emite un comando local `WarnInvoiceRetry(sagaId, orderId)` (sin contrato de transporte, como `AlertCompensationStuck`) además del paso de progreso `INVOICE_RETRY_WARNING`. La aplicación, tras commit, registra WARN con sagaId/orderId y sin datos personales, solo en esa transición (una vez). Un rollback no lo registra. Los vencimientos 4+ no repiten el WARN ni el paso de aviso.

Alternativas descartadas: loguear en el dominio (viola dominio puro); WARN por cada reintento (contradice D4); tabla de alertas (sobre-ingeniería).

### 3. Política y persistencia (migración nueva V21)

`CheckoutPolicy` gana `invoiceTimeout` (record de cinco plazos, validado positivo). La migración V21, expandir (nunca toca V19/V20):

- `UPDATE checkout_saga SET policy = policy || '{"invoiceTimeout":"PT30S"}'::jsonb` sobre todas las filas (activas incluidas).
- Reemplaza el CHECK de `state` para incluir `ISSUING_INVOICE`.
- Reemplaza el CHECK de `retries` por `retries >= 0 AND (retries <= 3 OR state = 'ISSUING_INVOICE')`, manteniendo 0..3 en compensaciones y sin tope (hasta el máximo entero) solo en ISSUING_INVOICE.
- Reemplaza el CHECK de `checkout_command_outbox.topic` para incluir `billing.checkout-commands`.

`SchemaIT` actualiza su expectativa de versión a "21" (única ruta con ventana abierta). No reabre COMPLETED/FAILED ni emite facturas retrospectivamente.

Alternativas descartadas: editar V19 (prohibido, migración publicada); tabla nueva para el plazo (no aporta); `retries` sin límite global (rompería el presupuesto de compensación).

### 4. Transporte y consumo sin acoplar contextos

`IssueInvoice` se serializa al topic `billing.checkout-commands` con clave sagaId desde el relay de comandos existente (`CheckoutCommandKafkaRelay`), añadiendo el caso al discriminador de topics; `WarnInvoiceRetry` y `ConfirmOrder`/`RejectOrder` siguen sin contrato remoto. El consumidor de respuestas (`ordering.checkout-replies`, grupo `checkout-orchestrator`) reconoce `InvoiceIssued` v1 y lo traduce a `CheckoutReply.InvoiceIssued`; un mensaje inválido es veneno y una saga inexistente es anomalía, según las reglas ya vigentes. No hay llamada en memoria a Facturación ni importación de sus clases.

Alternativas descartadas: un relay nuevo (reutiliza el existente); consumir `InvoiceIssued` en otro grupo (rompe la partición por sagaId); dependencia Java hacia `billing` (rompe ADR 0014).

### 5. Progreso v2 y apoyo a los tests

El productor de progreso pasa a emitir `order.checkout-progressed.v2` para todos los pasos. Los reintentos intermedios de factura no generan entradas; solo `INVOICE_REQUESTED`, `INVOICE_RETRY_WARNING` (una vez) e `INVOICE_ISSUED`. `CheckoutSupport.settleCheckout` drena además el relay de Facturación; los IT que esperaban COMPLETED tras el cobro drenan Facturación y siguen esperando COMPLETED, o comprueban ISSUING_INVOICE cuando eso es lo que prueban. Ninguna aserción se debilita.

Alternativas descartadas: emitir v1 y v2 a la vez (los lectores ya admiten ambos; duplicar el topic ensucia la historia); fixture por reintento (contradice D4/D5).

### 6. Reembolso con factura pendiente (límite conocido, documentado)

Un reembolso de un pedido PAID con la factura todavía pendiente no se bloquea: la factura se emite igualmente y la rectificativa sigue siendo futura. Se documenta en `docs/lab-s22.md` y no se cambia ningún flujo de reembolso.

## Reglas de arquitectura

Dependencias que ArchUnit seguirá verificando, sin reglas nuevas:

- `ordering.domain`/`application` no importan `billing`, `inventory`, `payments` ni sus clases; la conexión es exclusivamente contractual por Kafka (ADR 0014 y 0021). `IssueInvoice`/`InvoiceIssued` son tipos del dominio de ordering y de su infraestructura.
- Kafka solo en infraestructura (`CheckoutCommandKafkaRelay`, `CheckoutRepliesListener`); `IssueInvoice` y `InvoiceIssued` son eventos/comandos de dominio creados por el agregado o traducidos por adaptadores, nunca por `domain`/`application` con dependencia de `org.apache.kafka`.
- `billing.checkout-commands` lo declara el config de Facturación; ordering solo publica hacia ese topic por su outbox.
- Mappers dedicados y package-private; `CheckoutPolicy`/`CheckoutCommand`/`CheckoutReply` siguen siendo records/interfaces selladas en `ordering.domain.checkout`.

## Decisiones tomadas sin consulta

Todas las decisiones de fondo proceden de D1–D7, ADR 0021/0022 y el enunciado del paso 10. El apply
usó la opción más conservadora compatible con esas fuentes para los siguientes aspectos no cubiertos
literalmente; una persona debe revisarlos en el PR.

1. **Plazo de factura sin editar zona protegida.** `application.properties` está protegido y la
   ventana abierta solo cubre `SchemaIT`. `CheckoutConfiguration` lee
   `shop.checkout.invoice-timeout` con valor por defecto `PT30S` en la anotación
   (`${shop.checkout.invoice-timeout:PT30S}`), igual que ya hacen los jobs con sus delays. El
   comportamiento es el exigido (30 s) y no se toca ningún archivo de configuración protegido. Si
   una persona quiere el valor visible en `application.properties`, es una edición suya de una
   línea.
2. **CHECK de `retries` en V21 también admite COMPLETED.** El diseño literal permitía más de tres
   solo en ISSUING_INVOICE, pero «Factura emitida completa la compra» exige conservar el contador al
   pasar a COMPLETED y el ejemplo contractual v2 admite `INVOICE_ISSUED` con reintentos 5 y
   `Integer.MAX_VALUE`. Un CHECK que solo exceptuara ISSUING_INVOICE rompería la persistencia de la
   propia transición que completa la compra. V21 usa
   `retries >= 0 AND (retries <= 3 OR state IN ('ISSUING_INVOICE', 'COMPLETED'))`; las
   compensaciones siguen limitadas a 0..3 y el contador no se usa para decidir dinero, stock ni
   compensar.
3. **Aviso de reintento con el patrón ya existente.** `WarnInvoiceRetry` es un comando local y se
   aplica con un puerto de salida y un adaptador de observabilidad que registran el WARN en
   `afterCommit`, copiando `AlertCompensationStuck` + `CheckoutCompensationLogAdapter`. No se añade
   tabla de alertas, no se registra desde el dominio y un rollback no deja aviso.
4. **Evidencia en rojo primero.** `CheckoutSagaInvoiceStepTest` se ejecuta en el homelab antes de
   tocar el dominio y su resultado rojo (fallo de compilación por tipos ausentes) queda registrado
   en `test-plan.md`, junto con la matriz de los 42 escenarios del delta.

## Risks / Trade-offs

- [La espera de factura mantiene PAID visible con compra aún no terminal] → semántica nueva ya aceptada en D5; el detalle del cliente no cambia y soporte muestra ISSUING_INVOICE.
- [Facturación comparte caída con ordering-service] → compromiso ya aceptado como Inventario (ADR 0022); no se vende como aislamiento.
- [Reintentos sin tope saturan el contador] → saturación en `Integer.MAX_VALUE` sin overflow; el máximo representa «al menos», no detiene el reintento; verificado con test de saturación.
- [Una respuesta de prueba del participante podía llegar al coordinador antiguo] → resuelto: el coordinador ya interpreta `InvoiceIssued`.
- [Cambio de firma de `CheckoutPolicy` (4→5 plazos)] → afecta a sus sitios de construcción (config, mapper, tests); no se añaden sobrecargas de compatibilidad; si un guardián se rompe se detiene el apply.
- [Reembolso con factura pendiente] → documentado como límite conocido; la rectificativa sigue futura.

## Migration Plan

1. Delta de specs revisado y `openspec validate --strict` en verde (este change).
2. Tests de transición de `CheckoutSaga` escritos y vistos en rojo antes de tocar el dominio.
3. Dominio (estado/paso/comando/respuesta/política), V21, transporte y productor v2, en ese orden.
4. Tests existentes ajustados (drenado del relay de Facturación, invariantes ampliadas) e IT de reinicio honesto.
5. Documentación (`docs/events.md`, `docs/lab-s22.md`, `workspace.dsl`) y propuesta en `person/` para `docs/domain/context-map.md` (relación 5c).
6. `verify-quality.sh --fast` en verde y, antes de cerrar, los IT de `ordering`/`identity` en el homelab; `--full` lo ejecuta una persona.

Rollback: antes de activar el productor v2 no hay vuelta a lectores solo-v1 sin el procedimiento descrito; las tablas/topics/contratos aditivos se conservan.

## Open Questions

Ninguna que cambie las specs, el enfoque o las tareas. El número exacto de la migración (V21) y de la versión esperada en `SchemaIT` se revalidan al implementar.
