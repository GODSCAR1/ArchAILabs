# Design

## Context

See proposal.md — Why. Estado actual relevante:

- `Order.refund()` crea `new OrderRefunded(id, version, occurredAt, previous)` **sin líneas**, pese a que el agregado tiene `this.lines`. `OrderCancelled` y `OrderConfirmed` sí las llevan.
- `OrderIntegrationEventMapper.message(...)` devuelve `null` para `OrderRefunded` (`case OrderRefunded ignored -> null`), por lo que el `message` del outbox queda nulo y el relay (`message IS NOT NULL AND published_at IS NULL`) no lo publica.
- El consumidor de catalog (`OrderEventMessageMapper.toCommand`) ignora `OrderRefunded` con `default -> Optional.empty()`, y `OrderEventsListener` confirma el offset.
- `ProductSalesViewMongoAdapter.revertSale` ya decrementa `unitsSold` (usado hoy por `OrderCancelled` desde `PAID`) y `BestSellersMongoAdapter.findTop` lee sin filtrar el signo de `unitsSold`.
- El contrato ya fija `toStatus=REFUNDED` en el vocabulario de estados, pero no hay tipo `OrderRefunded`.

## Goals / Non-Goals

**Goals:**

- Publicar `OrderRefunded` con líneas autosuficientes y proyectarlo en catalog como reversión de la venta.
- Mantener la proyección idempotente por `(productId, eventId)` y el ranking de más vendidos sin unidades negativas.

**Non-Goals:**

- No backfillear filas de reembolso con `message` nulo (se dejan huérfanas; ver Risks).
- No cambiar el payload interno `order.refunded.v1` del outbox (lo consumen las proyecciones del ADR 0018; fuera de alcance).
- No añadir migración, dependencias, reglas de ArchUnit, guardianes ni configuración de seguridad.

## Decisions

### 1. Añadir `lines` al evento de dominio `OrderRefunded`

`OrderRefunded` pasa a `record OrderRefunded(UUID orderId, List<OrderLine> lines, int aggregateVersion, Instant occurredAt, OrderStatus fromStatus)` con constructor compacto `lines = List.copyOf(lines)`, y `Order.refund()` lo rellena con `this.lines`. Es el único origen viable de cantidades para el mapper de integración, que solo recibe el evento y no puede consultar repositorios.

- **Alternativa descartada**: reconstruir las líneas en el adapter consultando el outbox de `OrderPlaced` del mismo pedido. Rompe la autosuficiencia del evento, añade una dependencia de lectura en el adapter y complica el backfill. Rechazada por la persona (decisión 1).

### 2. Esquema y ejemplo `order-refunded.v1.*` espejo de `order-cancelled.v1.*`

Nuevo par en `api/events/` con `type` const `OrderRefunded`, `payload.required` `["fromStatus", "toStatus", "lines"]`, `toStatus` const `REFUNDED`, líneas con `productId` UUID y `quantity` entera positiva, y `aggregateVersion` mínimo 2. Sin `fixedAmount` ni datos personales. Los cinco pares existentes no se tocan.

- **Alternativa descartada**: reutilizar `order-cancelled` con un campo extra. El contrato es por tipo; cada tipo tiene su esquema y ejemplo propios (ADR del contrato).

### 3. Traducción en `OrderIntegrationEventMapper` reutilizando `transitionPayload`

Nuevo caso `case OrderRefunded refunded -> refunded(refunded, eventId)` y método privado `refunded(...)` que construye el sobre con `header(...)` y `transitionPayload(refunded.fromStatus(), OrderStatus.REFUNDED, refunded.lines())`, espejo de `cancelled(...)`. `fromStatus` es no nulo en el record (PAID o SHIPPED), así que no hace falta `requireVersion`/`requireTime` ni comprobación de nulidad. Si `refunded.lines()` está vacío, lanza `IllegalArgumentException` (espejo de `confirmed` sin importe), porque el esquema exige líneas no vacías.

### 4. Consumidor: `OrderRefunded` → `SalesAction.REVERT` sin ramificar por `fromStatus`

En `OrderEventMessageMapper.toCommand` se añade `case "OrderRefunded" -> Optional.of(command(message, SalesAction.REVERT))`. A diferencia de la cancelación, no hay que clasificar por `fromStatus`: tanto PAID como SHIPPED significan "la venta se registró en la confirmación", de modo que revertir la venta es correcto en ambos casos.

- **Alternativa descartada**: ramificar por `fromStatus` como en la cancelación. No aporta nada; el reembolso siempre revierte una venta ya registrada.

### 5. Vista admite negativo; el ranking filtra `unitsSold >= 0`

`ProductSalesViewMongoAdapter.revertSale` no cambia: `unitsSold` puede quedar negativo (la vista es una suma conmutativa de los eventos del topic). `BestSellersMongoAdapter.findTop` añade el filtro `unitsSold >= 0` para que un producto con saldo negativo no aparezca en el ranking; un producto con cero unidades vendidas (solo reservas, o venta cancelada desde PAID) sigue apareciendo como hoy. Decisión de la persona (decisión 4).

- **Alternativa descartada**: aplicar un suelo a cero en `revertSale`. Ocultaría el desajuste contable y rompería la conmutatividad de la suma.

### 6. Filas de reembolso con `message` nulo se dejan huérfanas

No hay migración. Los reembolsos posteriores a este change se publican; los anteriores quedan sin publicar (hueco documentado en `docs/events.md`). Decisión de la persona (decisión 2).

- **Alternativa descartada**: backfill con migración V17. Rompería el guardian `SchemaIT` (versión esperada `16`→`17`) y exigiría re-derivar líneas desde `OrderPlaced`/`orders`. Rechazada.

## Reglas de arquitectura

- ordering: el cambio vive en `domain` (`Order`, `OrderRefunded`) y en `infrastructure.adapters.out.events` (`OrderIntegrationEventMapper`). No introduce dependencias nuevas; `domain` sigue sin Spring/JPA/Jackson. `OrderingKafkaArchitectureTest`/`ArchitectureTest` no cambian.
- catalog: el cambio vive en `adapters.in.messaging` (`OrderEventMessageMapper`) y en `adapters.out.mongo` (`BestSellersMongoAdapter`). `catalog.domain`/`catalog.application` no ganan dependencias de Kafka; `@KafkaListener` sigue solo en `adapters.in.messaging`. `CatalogKafkaArchitectureTest` (guardián) no cambia.

## Risks / Trade-offs

- [Reembolso histórico huérfano] Un pedido reembolsado antes de este change no se publica, de modo que la vista puede sobre-contar sus unidades vendidas. → Hueco documentado en `docs/events.md`; solo afecta datos previos al despliegue.
- [Pérdida de reembolsos por orden de despliegue] Si ordering se despliega antes que catalog, el consumidor descarta `OrderRefunded` por tipo desconocido y confirma el offset. → Desplegar catalog primero (ver Migration Plan).
- [Saldo negativo en la vista] Una reversión sin venta registrada (pedido importado o confirmación histórica incompleta) deja `unitsSold` negativo. → Es el comportamiento acordado; el ranking lo filtra.
- [Firma del evento de dominio] Cambiar `OrderRefunded` obliga a actualizar cuatro constructores en tests unitarios y un IT. → Actualizarlos en el mismo change; ningún test guardián usa `Object`/`Object[]` en esa firma.

## Migration Plan

1. Desplegar **catalog-service** (consumidor que ya entiende `OrderRefunded`). Aún no llegan reembolsos; sin pérdida.
2. Desplegar **ordering-service** (productor). Los reembolsos nuevos se publican y catalog los proyecta.
3. Rollback: si hay que revertir ordering, catalog ya entiende el tipo y no pierde eventos; el replay no es necesario porque `retention.ms=-1` y el grupo usa `auto-offset-reset=earliest` solo para arranque en frío.

## Open Questions

Ninguna. Las cuatro decisiones quedaron resueltas con la persona antes de cerrar la propuesta.
