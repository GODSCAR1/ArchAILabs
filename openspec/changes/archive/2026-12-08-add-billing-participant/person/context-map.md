# PERSONA — Actualización mínima de docs/domain/context-map.md

No es el mapa activo. Aplicar estos bloques tras revisión del ADR 0022; no reordenar ni corregir
otras deudas históricas del mapa. No crear una excepción de persistencia ni un puerto Java.

## Datos y propiedad: añadir tras los participantes de checkout

**Participante de Facturación (lab S22, ADR 0022):** `billing` vive dentro de ordering-service y es
dueño exclusivo de `billing_invoice` y `billing_checkout_outbox`. Guarda facturas simuladas,
no fiscales (invoiceId, orderId, sagaId, total, currency, issuedAt) y respuestas durables.
La emisión es idempotente por sagaId; factura y respuesta comparten transacción de Billing.
Ningún otro contexto lee/escribe sus tablas y Billing no consulta persistencia de Pedidos,
Inventario, Pagos ni Identidad. No hay FK a pedidos ni llamadas en memoria al coordinador.

**Preparación frente a activación:** Billing recibe comandos y publica respuestas; el checkout
todavía no los produce ni interpreta InvoiceIssued. Los lectores de OrderCheckoutProgressed están
preparados para v1/v2, pero el productor sigue emitiendo v1. La activación del paso final pertenece
a `activate-checkout-invoice-step` y no está implementada por este change.

## Contextos: sustituir solo la fila Facturación

| Contexto | Módulo | Responsabilidad | Agregados | Subdominio |
|---|---|---|---|---|
| Facturación | `billing`, en ordering-service | Emisión simulada durable de factura; factura rectificativa sigue futura | `Invoice` (simulada) | generic |

No atribuir a este módulo un documento fiscal válido. No convertir `exports` en Facturación.

## Relaciones: añadir fila 5c

| # | Upstream → Downstream | Patrón | Se integra por | Desde (código previsto) | Estado tras primer change |
|---|---|---|---|---|---|
| 5c | Pedidos ⇄ participante de Facturación | Comandos/respuestas con lenguaje publicado, SAGA orquestada | `billing.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; respuestas por `billing_checkout_outbox` | `ordering.infrastructure.adapters.out.messaging` → `billing.infrastructure.adapters.in.messaging`; `billing.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | Participante preparado; productor de comandos y consumo semántico de respuesta aún no activos (ADR 0022) |

La fila 12 sigue documentando la relación futura por confirmación/anulación/reembolso, ahora con
nota: «Emisión del checkout se orquestará por 5c; rectificativas por anulación/reembolso siguen
futuras». No habilitar esas rectificativas como efecto de este change.

## Mapa Mermaid y paquete publicado

- Cambiar etiqueta de FAC de «futuro» a «billing · generic; participante preparado».
- Añadir relación discontinua PED ↔ FAC rotulada «5c · comandos/respuestas Kafka; activación pendiente».
- Conservar la relación de Pagos a Facturación como futura para rectificativas.
- Añadir fila de paquete publicado: `billing` | ninguno | contratos Kafka; no fachada Java.

## Catálogo de propietarios de la regla existente

Destino protegido: `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java`.
PERSONA añade exclusivamente estas entradas a OWNER, sin alterar reglas, DEBT ni aserciones:

```java
Map.entry("billing_invoice", "billing"),
Map.entry("billing_checkout_outbox", "billing"),
```

Es registro de propiedad exigido por la tabla nueva y ADR 0014, no una protección nueva del paso 10.
No añadir Billing a baselines, no excluirlo del análisis ni permitir accesos cruzados.
