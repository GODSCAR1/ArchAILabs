# Spec Delta

## Purpose

Mantener una vista de ventas y reservas por producto derivada por completo de los eventos de Pedidos, y servir la consulta de más vendidos leyendo únicamente esa vista.

## ADDED Requirements

### Requirement: Reserva proyectada al crear un pedido

El sistema SHALL incrementar las unidades reservadas de cada producto cuando consume un evento de creación de pedido, sumando la cantidad de cada línea. SHALL proyectar solo el identificador de producto y la cantidad; SHALL no proyectar datos personales del cliente.

#### Scenario: La creación incrementa las unidades reservadas
- **WHEN** llega un evento de creación con líneas de productos y cantidades
- **THEN** las unidades reservadas de cada producto aumentan en la cantidad de su línea
- **AND** las unidades vendidas no cambian

#### Scenario: La creación no proyecta datos personales
- **WHEN** el evento de creación incluye el identificador y el nombre del cliente
- **THEN** la proyección no los conserva ni los expone en la vista

### Requirement: Venta proyectada al confirmar un pedido

El sistema SHALL, al consumir un evento de confirmación, incrementar las unidades vendidas y decrementar las unidades reservadas de cada producto en la cantidad de su línea.

#### Scenario: La confirmación convierte la reserva en venta
- **WHEN** llega un evento de confirmación con líneas de productos y cantidades
- **THEN** las unidades vendidas de cada producto aumentan en la cantidad de su línea
- **AND** las unidades reservadas de cada producto disminuyen en la misma cantidad

### Requirement: Cancelación proyectada según el estado previo

El sistema SHALL proyectar un evento de cancelación según el estado previo del pedido. Con estado previo de creación o de pago en curso, SHALL liberar la reserva decrementando las unidades reservadas. Con estado previo de pagado, SHALL revertir la venta decrementando las unidades vendidas. Con cualquier otro estado previo, SHALL tratarlo como fallo permanente sin reintentos.

#### Scenario: Cancelación antes de pagar libera la reserva
- **WHEN** llega una cancelación cuyo estado previo es de creación o de pago en curso
- **THEN** las unidades reservadas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades vendidas no cambian

#### Scenario: Cancelación tras pagar revierte la venta
- **WHEN** llega una cancelación cuyo estado previo es de pagado
- **THEN** las unidades vendidas de cada producto disminuyen en la cantidad de su línea
- **AND** las unidades reservadas no cambian

#### Scenario: Cancelación con estado previo no soportado es un fallo permanente
- **WHEN** llega una cancelación cuyo estado previo no es creación, pago en curso ni pagado
- **THEN** el evento va al topic de fallos sin reintentos
- **AND** la vista de ventas y reservas queda sin cambios

### Requirement: Eventos ajenos ignorados

El sistema SHALL ignorar los eventos cuyo tipo no proyecta, incluidos los de pago, sin alterar la vista ni enviarlos al topic de fallos.

#### Scenario: Los eventos de pago no cambian la vista
- **WHEN** llega un evento de inicio o de abandono de pago
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

#### Scenario: Un tipo desconocido no cambia la vista
- **WHEN** llega un evento con un tipo que el sistema no conoce
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

### Requirement: Proyección idempotente

El sistema SHALL aplicar cada evento una sola vez. La comprobación de que un evento ya fue aplicado y su efecto SHALL resolverse en una única operación atómica por producto, de modo que un evento duplicado o procesado en concurrencia SHALL no duplicar su efecto.

#### Scenario: El mismo evento dos veces aplica una sola vez
- **WHEN** el mismo evento se entrega dos veces
- **THEN** las unidades vendidas y reservadas reflejan un único efecto
- **AND** el identificador del evento queda registrado una sola vez

#### Scenario: El mismo evento desde dos hilos aplica una sola vez
- **WHEN** el mismo evento se procesa de forma concurrente
- **THEN** las unidades vendidas y reservadas reflejan un único efecto

### Requirement: Fallos permanentes y transitorios

El sistema SHALL enviar al topic de fallos, sin reintentos, los mensajes con JSON inválido, con versión de contrato distinta de 1 y las cancelaciones con estado previo no soportado. SHALL reintentar dos veces los fallos transitorios y, si persisten, enviarlos al topic de fallos. Un fallo en el mensaje SHALL no bloquear la partición.

#### Scenario: JSON inválido va al topic de fallos sin reintentos
- **WHEN** llega un mensaje con JSON inválido
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios y los mensajes posteriores se siguen consumiendo

#### Scenario: Versión de contrato distinta de 1 va al topic de fallos sin reintentos
- **WHEN** llega un evento con versión 99
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios

#### Scenario: Fallo transitorio se reintenta y aplica una sola vez
- **WHEN** el almacenamiento falla en el primer intento y se recupera
- **THEN** el evento se aplica una sola vez tras el reintento

### Requirement: Consulta de más vendidos

El sistema SHALL exponer la consulta de más vendidos leyendo únicamente la vista de ventas, ordenada por unidades vendidas de forma descendente, con un límite de resultados acotado y por defecto.

#### Scenario: Más vendidos devuelve el ranking
- **WHEN** un cliente consulta los más vendidos
- **THEN** responde 200 con los productos ordenados por unidades vendidas de forma descendente
- **AND** cada resultado incluye el identificador de producto, las unidades vendidas, las reservadas y la fecha más reciente de los eventos aplicados

#### Scenario: Límite inválido se rechaza
- **WHEN** un cliente consulta los más vendidos con un límite fuera del rango permitido
- **THEN** responde 400 con un ProblemDetail de tipo `https://api.master-acdc.dev/problems/invalid-limit`
- **AND** la vista queda sin cambios

### Requirement: Datos personales no mapeados

El mensaje que el sistema deserializa SHALL no mapear el identificador ni el nombre del cliente, aun cuando el evento los incluya.

#### Scenario: El mensaje ignora los datos personales
- **WHEN** el sistema deserializa un evento de creación que incluye el identificador y el nombre del cliente
- **THEN** el mensaje resultante no contiene ninguno de esos dos campos
