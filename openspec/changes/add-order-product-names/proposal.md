# Proposal

## Why

El detalle del pedido identifica sus productos, pero no muestra sus nombres actuales. Esta lectura debe seguir disponible aunque falle Catálogo.

## What Changes

- Catálogo publica una consulta interna por identificadores con id, SKU y nombre actual, protegida como la consulta de precios.
- El detalle de pedido añade el nombre por línea y la disponibilidad de Catálogo; distingue un producto inexistente de una caída.
- Se mantienen los permisos, el alcance por propietario y los demás campos existentes.
- Se regeneran y comprueban los contratos HTTP compatibles.

## Capabilities

### New Capabilities

- `catalog-product-lookup`: consulta interna de productos por identificador.

### Modified Capabilities

- `ordering`: nombres actuales y degradación en el detalle del pedido.

## Impact

`catalog-service`, `ordering-service`, sus pruebas y contratos HTTP, y la documentación de arquitectura. La relación 1 del mapa de contextos ya recoge la ampliación aprobada.

## Non-goals

- Modificar el endpoint de precios, el listado o las operaciones de escritura de pedidos.
- Persistir nombres históricos, añadir caché o cambiar reservas y stock.
