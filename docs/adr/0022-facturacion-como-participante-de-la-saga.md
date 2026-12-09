# ADR 0022 — Facturación como participante de la SAGA

- Estado: aceptado (lab S22, 2026-12-08; decisiones de Oscar Torrens durante la propuesta del change `add-billing-participant`)
- Amplía: ADR 0021, punto 2 (el flujo objetivo añade la emisión de factura, reintentable, después de confirmar el pedido). El resto del 0021 sigue vigente.
- Evidencias: `docs/lab-s22-enunciado.md` (sección 10), `openspec/changes/add-billing-participant/` (decisiones D1–D7 en `person/decisions.md`)
- Relacionados: ADR 0013 (contextos), 0014 (integración), 0018 (CQRS), 0021 (SAGA por mensajes)

## Contexto

Facturación ya existe como contexto generic, pero no tiene módulo. El checkout actual confirma
PAID y termina COMPLETED al aceptar el cobro. El lab requiere añadir emisión reintentable después
de confirmar; un paso posterior al pivote no debe rechazar por negocio.

## Decisión

1. Materializar el contexto en `billing`, dentro de ordering-service como Inventario. Compartir
   proceso e infraestructura no permite llamar al coordinador en memoria ni compartir tablas.
2. El participante emite una **factura simulada durable, no fiscal** con invoiceId, orderId,
   sagaId, total, currency e issuedAt. Sus tablas `billing_invoice` y `billing_checkout_outbox`
   tienen a Billing como único dueño. No hace FK ni consultas a tablas de otros contextos.
3. Recibe `IssueInvoice` v1 por `billing.checkout-commands` con clave sagaId y responde
   `InvoiceIssued` v1 por `ordering.checkout-replies`, mediante outbox propio. Solo respuesta
   de éxito, sin rechazo comercial ni mensaje de fallo técnico.
4. sagaId es la identidad idempotente de emisión. Repetir con datos compatibles responde la misma
   factura y fecha; contradicciones son anomalías de integración, nunca una nueva factura.
   Emisión y respuesta son atómicas; la entrega es al menos una vez, no exactly-once.
5. El flujo objetivo extiende ADR 0021 §2: crear PENDING → reservar (compensable) → cobrar
   (pivote) → confirmar a PAID (reintentable local) → emitir factura (reintentable).
   El estado PAID no se retrasa; COMPLETED se alcanzará solo tras InvoiceIssued.
6. En la **activación posterior**, la espera de factura tendrá plazo persistido de 30 s, reenvío
   idempotente sin agotamiento, WARN observable desde el tercer vencimiento y ningún estado
   atascado o endpoint nuevo. La indisponibilidad no devuelve dinero, libera stock ni rechaza.
7. `OrderCheckoutProgressed` v2 representa la espera y emisión; v1 permanece inalterado. Todos
   los lectores deben admitir v1/v2 antes de habilitar el productor v2. Los tipos de ciclo de
   vida no adoptan v2 por esa excepción.
8. El progreso de factura solo registra solicitud, cruce del tercer vencimiento una vez y emisión.
   Soporte muestra el último contador/plazo publicados, no el progreso vivo entre intentos.
   El detalle del cliente, autoridades y endpoints no cambian.
9. La activación agregará invoiceTimeout=PT30S a las políticas persistidas de todas las filas,
   activas incluidas, por migración expandir nueva. Nunca modificar V19, reabrir COMPLETED ni
   emitir retrospectivamente.
10. Entregas separadas: `add-billing-participant` instala participante/contratos/lectores, sin
    activar el paso ni producir v2. Un futuro `activate-checkout-invoice-step` empieza con tests
    de transición de dominio antes del código y amplía las invariantes del paso 9.

## Consecuencias

- (+) Facturación conserva propiedad de sus datos y se puede extraer más adelante.
- (+) Duplicados/reinicio no emiten dos facturas; el flujo no compensa una venta válida por una
  indisponibilidad posterior al pivote.
- (+) Lectores desplegados primero evitan mensajes v2 legítimos enviados al DLT por binarios antiguos.
- (−) El proceso compartido no aísla una caída completa de ordering-service.
- (−) PAID con compra todavía en curso es una combinación nueva, pendiente de activar.
- (−) El soporte no conoce cada intento cuando el historial está deliberadamente acotado.
- (−) No satisface obligaciones fiscales ni introduce rectificación de facturas.

## Alternativas

- Facturar dentro de Pedidos/Pagos: mezcla contextos y contradice ADR 0013/0014.
- Servicio nuevo: descartado por alcance del lab frente al módulo decidido por PERSONA.
- HTTP síncrono o llamada en memoria: descartados por ADR 0021 y D1.
- Emitir antes de cobrar/confirmar: orden incorrecto respecto al pivote.
- Devolver/rechazar si la factura no responde: confunde fallo técnico con decisión de negocio.
- Ampliar v1: descartado; sus lectores y vocabulario son cerrados, se conserva la versión publicada.

## Alcance de verificación

Este ADR documenta la decisión; no acredita implementación. Tests de participante, contratos y
lectores pertenecen al primer change; transiciones/timeouts/reinicio de la SAGA e invariantes
ampliadas al segundo. Nuevas reglas del harness quedan en otro change, no en este ADR como tarea.
