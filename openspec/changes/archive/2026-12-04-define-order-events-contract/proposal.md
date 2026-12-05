# Proposal

## Why

El laboratorio S24 necesita un contrato de integración de Pedidos antes de publicar su historial en Kafka. Definir ahora los datos y la retención evita que la futura migración de las proyecciones pierda snapshots, transiciones o importes del ADR 0018.

## What Changes

- Añadir Kafka `apache/kafka:4.2.1` al stack local: listener interno `kafka:19092` y listener externo `localhost:9092`, publicado en loopback mediante `compose.local.yaml`.
- Declarar desde ordering-service el topic `ordering.order-events`, clave `orderId`, seis particiones y `retention.ms=-1`, conservando el log completo sin compactación ni límite de retención por tamaño.
- Publicar en `api/events/` un JSON Schema y un ejemplo por tipo: `OrderPlaced`, `OrderPaymentStarted`, `OrderPaymentAbandoned`, `OrderConfirmed` y `OrderCancelled`. El sobre incluye `eventId`, `type`, `version`, `occurredAt`, `orderId`, `aggregateVersion` y `payload`.
- Usar `productId` y `quantity` en las líneas. Conservar snapshots de cliente y nombres en `OrderPlaced`, estados de las transiciones e importe fijado en `OrderConfirmed`, para permitir su futura traducción a las entradas de los proyectores existentes.
- Crear `docs/events.md` con tabla de topics, campos, consumidores previstos y reglas de evolución. Identificar `customerId` y `customerName` como datos personales utilizados exclusivamente por consumidores internos de ordering; el futuro mensaje de catalog no los mapeará.
- Registrar la decisión humana sobre datos personales y retención indefinida en un ADR nuevo (siguiente número libre, actualmente 0019), incluyendo imposibilidad de borrar un mensaje concreto de Kafka y alternativas de topic interno separado o borrado criptográfico para producción.
- Incorporar tests del productor que validen todos los ejemplos contra sus esquemas y detecten contratos inválidos, sin serializar todavía eventos reales.
- Añadir Kafka real a la infraestructura compartida de Testcontainers y verificar con AdminClient que el contexto declara el topic correctamente. Las comprobaciones de Compose y listeners quedan como operación manual que la persona registrará en `docs/lab-s24.md`.

## Capabilities

### New Capabilities

- `order-events-contract`: contrato versionado de integración de Pedidos, su topic de distribución y sus ejemplos verificables.

### Modified Capabilities

Ninguna. El historial durable, las lecturas y las ventas diarias mantienen sus requisitos actuales; no cambia todavía su transporte.

## Non-goals

- Relay Kafka, publicación real, serialización/traducción de eventos de dominio, migraciones del outbox y sustitución del relay HTTP.
- Consumidores, DLT, vistas de ventas de Catálogo, endpoints y migración de los runners de proyección.
- `OrderRefunded` (paso 10) y representación de pedidos importados. Ambos requieren resolución antes de migrar completamente las proyecciones en el paso 9; estos cinco tipos no garantizan por sí solos reconstruir todo el histórico.
- Resolver hotspots de negocio abiertos, modificar proyectores, introducir lecturas entre servicios para reconstruir snapshots o implantar las alternativas de privacidad de producción.

## Impact

- Raíz del repositorio (= ordering-service): `compose.yaml`, `compose.local.yaml`, `api/events/`, configuración de infraestructura de ordering y tests unitarios de contrato/configuración.
- Documentación: `docs/events.md`, nuevo ADR e índice, `docs/architecture/workspace.dsl` y diagramas regenerados para representar Kafka y la administración del topic, sin representar consumidores como implementados.
- Dependencias previstas: soporte Kafka de Spring Boot, módulo Kafka de Testcontainers y validador JSON Schema de test. Su incorporación a `pom.xml` está autorizada para planificar, no para editar sin ventana protegida.
- Ampliación de `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java`, base común importada por `IntegrationTest`, con autorización pendiente de su ruta protegida. El IT nuevo comparte el contexto existente, sin configuración propia.
- El ADR y su índice también requieren autorización de las rutas exactas antes de apply. Esta propuesta solo escribe artefactos dentro del change.
- No cambia el contrato HTTP ni las relaciones ejecutadas entre bounded contexts. Los ADR 0013, 0014, 0017 y 0018 siguen siendo las referencias de límites, integración y proyección.
