# Propuesta PERSONA — docs/domain/context-map.md (relación 5c)

Zona protegida: este fichero lo edita una persona. Aquí va la propuesta exacta de los cambios mínimos
que la activación del paso de factura hace necesarios, para que PERSONA los aplique al revisar el PR.

## 1. Diagrama de contextos (relación 5c)

Antes (línea 109):

```
  PED <-. "5c · comandos/respuestas Kafka; activación pendiente" .-> FAC
```

Después:

```
  PED <-. "5c · comandos/respuestas Kafka" .-> FAC
```

## 2. Tabla de relaciones, fila 5c (columna Estado)

Antes (línea 128):

```
| 5c | Pedidos ⇄ participante de Facturación | Comandos y respuestas con lenguaje publicado, SAGA orquestada | `billing.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; respuestas por `billing_checkout_outbox` | `ordering.infrastructure.adapters.out.messaging` → `billing.infrastructure.adapters.in.messaging`; `billing.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | participante preparado; el productor de `IssueInvoice` y el consumo de `InvoiceIssued` llegan con `activate-checkout-invoice-step` (ADR 0022) |
```

Después (solo cambia la columna Estado):

```
| 5c | Pedidos ⇄ participante de Facturación | Comandos y respuestas con lenguaje publicado, SAGA orquestada | `billing.checkout-commands` / `ordering.checkout-replies`, clave `sagaId`; respuestas por `billing_checkout_outbox` | `ordering.infrastructure.adapters.out.messaging` → `billing.infrastructure.adapters.in.messaging`; `billing.infrastructure.adapters.out.messaging` → `ordering.infrastructure.adapters.in.messaging` | ✅ participantes y orquestador conectados a POST /api/orders 202 (ADR 0021, 0022) |
```

## 3. Bloque descriptivo de Facturación (líneas 54-55)

Antes:

```
transacción de Billing. Ningún otro contexto lee ni escribe sus tablas, y Billing no consulta la
persistencia de Pedidos, Inventario, Pagos ni Identidad: no hay FK a pedidos ni llamadas en memoria
al coordinador. Hasta `activate-checkout-invoice-step`, el checkout no produce `IssueInvoice` ni
interpreta `InvoiceIssued`, y el progreso sigue saliendo en v1 aunque los lectores aceptan v1 y v2.
```

Después (solo las dos últimas frases):

```
transacción de Billing. Ningún otro contexto lee ni escribe sus tablas, y Billing no consulta la
persistencia de Pedidos, Inventario, Pagos ni Identidad: no hay FK a pedidos ni llamadas en memoria
al coordinador. Con `activate-checkout-invoice-step`, el checkout produce `IssueInvoice` e interpreta
`InvoiceIssued`, y el progreso sale en v2; los lectores aceptan v1 y v2.
```

## Alcance

Estos son los únicos cambios de `context-map.md` que la activación exige. No se reordenan filas, no se
cambian claves de vista ni se tocan las relaciones 1, 2, 2b, 5b, 6, 6b o 12. La relación 12 (rectificativas
por anulación o reembolso) sigue siendo «futuro».
