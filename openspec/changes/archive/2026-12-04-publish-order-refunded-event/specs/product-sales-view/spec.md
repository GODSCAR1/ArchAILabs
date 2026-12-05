# Spec Delta

## Purpose

Proyectar el reembolso en la vista de ventas revirtiendo las unidades vendidas de cada línea, de forma idempotente y sin exponer unidades negativas en el ranking.

## ADDED Requirements

### Requirement: Reembolso proyectado como reversión de la venta
El sistema SHALL, al consumir un evento de reembolso, decrementar las unidades vendidas de cada producto en la cantidad de su línea, dejando las unidades reservadas sin cambios. La vista SHALL admitir un saldo de unidades vendidas negativo como suma conmutativa de los eventos del topic; SHALL no aplicar un suelo que oculte el desajuste.

#### Scenario: El reembolso revierte la venta
- **WHEN** llega un evento de reembolso con líneas de productos y cantidades
- **THEN** las unidades vendidas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades reservadas no cambian

## MODIFIED Requirements

### Requirement: Eventos ajenos ignorados
El sistema SHALL ignorar los eventos cuyo tipo no proyecta, incluidos los de pago, sin alterar la vista ni enviarlos al topic de fallos. `OrderRefunded` SHALL no ser un tipo ignorado: SHALL proyectarse como reversión de la venta.

#### Scenario: Los eventos de pago no cambian la vista
- **WHEN** llega un evento de inicio o de abandono de pago
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

#### Scenario: Un tipo desconocido no cambia la vista
- **WHEN** llega un evento con un tipo que el sistema no proyecta
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

### Requirement: Proyección idempotente
El sistema SHALL aplicar cada evento una sola vez, incluido el reembolso. La comprobación de que un evento ya fue aplicado y su efecto SHALL resolverse en una única operación atómica por producto, de modo que un evento duplicado o procesado en concurrencia SHALL no duplicar su efecto.

#### Scenario: El mismo evento dos veces aplica una sola vez
- **WHEN** el mismo evento se entrega dos veces
- **THEN** las unidades vendidas y reservadas reflejan un único efecto
- **AND** el identificador del evento queda registrado una sola vez

#### Scenario: El mismo reembolso dos veces aplica una sola vez
- **WHEN** el mismo evento de reembolso se entrega dos veces
- **THEN** las unidades vendidas reflejan un único efecto
- **AND** el identificador del evento queda registrado una sola vez

#### Scenario: El mismo evento desde dos hilos aplica una sola vez
- **WHEN** el mismo evento se procesa de forma concurrente
- **THEN** las unidades vendidas y reservadas reflejan un único efecto

### Requirement: Consulta de más vendidos
El sistema SHALL exponer la consulta de más vendidos leyendo únicamente la vista de ventas, ordenada por unidades vendidas de forma descendente, con un límite de resultados acotado y por defecto. SHALL no devolver productos con unidades vendidas negativas; un producto con cero unidades vendidas SHALL seguir apareciendo, de modo que una reversión que deje el saldo negativo no aparezca en el ranking, pero una que lo deje en cero sí.

#### Scenario: Más vendidos devuelve el ranking
- **WHEN** un cliente consulta los más vendidos
- **THEN** responde 200 con los productos ordenados por unidades vendidas de forma descendente
- **AND** cada resultado incluye el identificador de producto, las unidades vendidas, las reservadas y la fecha más reciente de los eventos aplicados

#### Scenario: Un producto con unidades negativas no aparece en el ranking
- **WHEN** un reembolso deja las unidades vendidas de un producto en negativas
- **THEN** ese producto no aparece en la consulta de más vendidos
- **AND** los demás productos conservan su posición por unidades vendidas descendentes

#### Scenario: Límite inválido se rechaza
- **WHEN** un cliente consulta los más vendidos con un límite fuera del rango permitido
- **THEN** responde 400 con un ProblemDetail de tipo `https://api.master-acdc.dev/problems/invalid-limit`
- **AND** la vista queda sin cambios
