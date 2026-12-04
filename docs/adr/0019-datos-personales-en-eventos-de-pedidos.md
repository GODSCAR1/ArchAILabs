# ADR 0019 — Datos personales en los eventos de Pedidos con retención indefinida

- Estado: aceptado (lab S24, 2026-12-03; decisión de Oscar Torrens durante la propuesta del change `define-order-events-contract`)
- Evidencias: `docs/lab-s24-enunciado.md` (pasos 2 y 9), `openspec/changes/define-order-events-contract/design.md`, `docs/events.md`, `api/events/`
- Relacionados: ADR 0014 (efectos entre contextos por eventos), ADR 0017 (servicios), ADR 0018 (CQRS en Pedidos)

## Contexto

- El topic `ordering.order-events` lo comparten dos tipos de consumidores: catalog-service (vista de ventas por producto) y, desde el paso 9 del lab, las proyecciones internas de ordering (resumen, detalle y ventas diarias, ADR 0018).
- El paso 9 exige reconstruir esas vistas solo desde el topic, sin cambiar su resultado. El resumen y el detalle guardan `customerId` y `customerName` en su snapshot (`OrderProjectionEvent.Snapshot`), así que `OrderPlaced` tiene que llevarlos.
- Para poder reconstruir, el topic se declara con `retention.ms=-1` (y `retention.bytes=-1`, sin compactación): los eventos no caducan nunca.
- Kafka no permite borrar un mensaje concreto. La retención, el borrado por rangos de offsets y la compactación no sirven para eliminar los datos de un cliente concreto que lo pida.

## Decisión

1. `OrderPlaced` v1 lleva en `payload` los datos personales `customerId` y `customerName`, junto a `placedAt` y el `productName` de cada línea. `ordering.order-events` conserva esos datos de forma indefinida (`retention.ms=-1`).
2. Solo los consumidores internos de ordering que los necesitan (proyecciones de resumen y detalle) usan `customerId` y `customerName`. Ventas diarias no los usa.
3. catalog-service no mapea `customerId` ni `customerName`: su `OrderEventMessage` no tiene esos campos. Esto limita el uso, no el acceso: cualquier consumidor del topic recibe los bytes. No es aislamiento por campo.
4. Los esquemas de `api/events/` y la tabla de `docs/events.md` marcan los dos campos como datos personales e indican qué consumidores los usan.

Cómo se comprueba: `OrderEventsContractDocumentationTest` (escenario "Decisión de privacidad documentada") contrasta los esquemas, `docs/events.md` y este ADR. El test de contrato del consumidor de catalog-service (change `project-order-events-in-catalog`) comprueba que su mensaje ignora esos campos.

## Consecuencias

- (+) Las vistas de Pedidos se reconstruyen solo desde el topic, sin llamadas entre servicios ni copias locales de clientes, que es lo que pide el paso 9.
- (+) Un solo topic y un solo contrato: menos piezas que mantener en el laboratorio.
- (−) Los datos personales de todos los pedidos quedan en el topic para siempre. Atender una petición de borrado de un cliente concreto obligaría a reescribir el topic entero.
- (−) Todo consumidor autorizado del topic, catalog incluido, recibe datos personales que no necesita. La restricción depende de la disciplina de cada consumidor y de su test de contrato, no del broker.
- (−) Sacar estos datos después (alternativas de abajo) es un cambio incompatible del contrato: exige una versión nueva de `OrderPlaced` y migrar los consumidores.

## Alternativas

- Topic interno separado: un topic solo para ordering con los snapshots completos, y un contrato público sin datos personales para catalog y otros. Descartada en el lab porque el paso 9 pide un único topic; es la opción recomendada para producción.
- Borrado criptográfico (crypto-shredding): cifrar `customerId`/`customerName` con una clave por cliente y destruir la clave para "borrarlo". Descartada en el lab por la gestión de claves que requiere; alternativa válida para producción.
- Omitir los datos personales del evento: descartada porque impide reconstruir las vistas actuales solo desde el topic.
