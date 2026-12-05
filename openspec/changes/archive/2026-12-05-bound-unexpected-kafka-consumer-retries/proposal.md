# Proposal

## Why

Los manejadores de Kafka de Catálogo y de las proyecciones de Pedidos reintentan indefinidamente cualquier excepción reintentable que no sea veneno. Un bug de un evento puede inmovilizar el consumo; el pendiente del lab S24 necesita distinguir indisponibilidad de infraestructura de errores inesperados sin perder eventos válidos durante una caída.

## What Changes

- Clasificar por toda la cadena de causas: primero veneno, después una lista selectiva de infraestructura y finalmente inesperadas. Conservar también los fatales predeterminados de Kafka como veneno, por decisión humana.
- Mantener infraestructura pendiente sin límite con el backoff actual: 500 ms iniciales, factor 2 y máximo 30 s, nunca al DLT.
- Para inesperadas, realizar tres reintentos adicionales al intento inicial, con esperas de 100, 200 y 400 ms; después, enviar al DLT y continuar con el siguiente evento de la misma partición.
- Acumular el presupuesto de inesperadas por registro y consumidor: cambiar de excepción o intercalar infraestructura no lo reinicia ni consume esperas de inesperadas durante la indisponibilidad.
- No avanzar el offset mientras el DLT no confirme la publicación; reintentar su entrega sin límite.
- Mantener un contrato documentado común y código local en los dos servicios, con pruebas equivalentes; sin biblioteca ni dependencia Maven nuevas.
- Añadir pruebas por los cinco consumidores y corregir los estímulos de indisponibilidad de los tests existentes, conservando sus garantías. Los deltas incluyen todos los escenarios vigentes de cada requisito modificado.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `product-sales-view`: distinguir los tres tipos de fallo al proyectar ventas y reservas; inesperadas acotadas y publicación durable al DLT.
- `stock-level-events`: aplicar la misma política al consumidor de disponibilidad, conservando DLT y partición de origen.
- `order-read-models`: recuperación y avance independientes de resumen y detalle, con inesperadas acotadas y sin convertir indisponibilidad en veneno.
- `daily-sales`: aplicar la política a ventas diarias sin perder idempotencia, reparación de escrituras parciales ni garantías de recuperación.

## Impact

- Catálogo: `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/OrderEventsConsumerConfiguration.java` (manejador compartido por pedidos y stock), política técnica local y tests de configuración/consumidores.
- Pedidos: `src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderProjectionsConsumerConfiguration.java`, política técnica local, `OrderEventsDeadLetters` solo si requiere ajustes de recuperación, y tests de resumen, detalle y ventas diarias.
- Documentación de implementación: tabla normativa común en `docs/events.md` y actualización del pendiente en `docs/lab-s24.md`.
- Los manejadores, `OrderEventsDeadLetters` y la infraestructura común de integración están protegidos. La implementación requiere intervención de una PERSONA o una ventana de autorización exacta; esta propuesta no la abre.
- No cambian contratos HTTP, esquemas de eventos, grupos, topics, particiones, persistencia de negocio ni dependencias entre contextos.

## Non-goals

- Implementar en esta fase, archivar o sincronizar specs.
- Rediseñar la concurrencia del grupo, añadir retry topics, métricas, alertas o un sistema de replay automático del DLT.
- Modificar relays, comandos, pasada legada, transacciones de negocio, cachés o los proyectores para esconder errores.
- Añadir almacenamiento durable del contador de reintentos, módulos compartidos o dependencias nuevas.
