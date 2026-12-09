# Spec Delta

## MODIFIED Requirements

### Requirement: Transacción única de progreso y efectos

Cada inicio, respuesta, timeout o relanzamiento SHALL confirmar conjuntamente progreso, historial de pasos aceptados, efectos locales sobre el pedido, sus eventos y comandos remotos durables. Un fallo SHALL revertir todos los efectos de esa operación y permitir repetirla desde el último progreso confirmado. SHALL no enviar mensajes remotos desde la transacción de aplicación.

#### Scenario: Fallo al encolar reserva revierte el inicio
- **WHEN** falla el registro de la solicitud de reserva al iniciar
- **THEN** no queda SAGA ni mensaje de esa operación y el pedido y el stock siguen como antes
- **AND** repetir el inicio puede registrar una sola reserva y un solo inicio de progreso

#### Scenario: Fallo local o de mensajes revierte la respuesta
- **WHEN** falla el guardado del progreso, del pedido, de su evento, de los pasos del historial o de un comando saliente al procesar una respuesta
- **THEN** no se confirma ningún efecto de esa transacción; pedido y stock conservan su estado previo y no se pierde el progreso anterior
- **AND** repetir la respuesta puede completar sus efectos una sola vez

### Requirement: Rechazo local con motivo conservado

Un rechazo de reserva SHALL confirmar FAILED y pedido REJECTED sin solicitar cobro ni liberación. Tras un rechazo de pago, el pedido SHALL seguir PENDING hasta confirmar la liberación. El motivo SHALL conservarse asociado al pedido en el progreso y su evento de rechazo, sin duplicarlo en los datos de escritura del pedido; su lectura HTTP SHALL proceder de las vistas.

#### Scenario: Stock insuficiente termina el checkout
- **WHEN** Inventario rechaza por stock insuficiente la reserva completa
- **THEN** quedan FAILED y pedido REJECTED con motivo INSUFFICIENT_STOCK en progreso y evento
- **AND** conserva identidad y líneas del pedido; el stock no cambia y no se solicita cobro ni liberación

#### Scenario: Producto desconocido termina el checkout
- **WHEN** Inventario rechaza la reserva por producto desconocido
- **THEN** quedan FAILED y pedido REJECTED con motivo UNKNOWN_PRODUCT en progreso y evento
- **AND** conserva identidad y líneas del pedido; ningún stock cambia y no se solicita cobro ni liberación

#### Scenario: Pago rechazado libera antes de rechazar
- **GIVEN** una reserva real aceptada y una solicitud de cobro
- **WHEN** llega un rechazo contractual del pago
- **THEN** solicita liberar stock y mantiene PENDING hasta que Inventario confirma la liberación
- **AND** después queda FAILED, pedido REJECTED y evento con motivo PAYMENT_DECLINED, sin anulación de cobro
- **AND** conserva identidad, líneas y total; el stock vuelve al inicial sin unidades extra

## ADDED Requirements

### Requirement: Pasos de compra observables y correlacionados

La compra SHALL registrar su inicio y cada avance aceptado con paso, identidad de pedido y SAGA, estado posterior, versión de SAGA y fecha de decisión. SHALL registrar motivo, compensación, reintentos y plazo cuando correspondan. SHALL no cambiar por ello la versión o ETag del pedido ni fabricar PAYING.

#### Scenario: Compra completada conserva reserva cobro y confirmación
- **WHEN** una compra nueva acepta reserva y cobro
- **THEN** su historia durable ordenada contiene OrderPlaced, inicio de compra, STOCK_RESERVED, PAYMENT_CAPTURED y OrderConfirmed
- **AND** el estado de SAGA registrado tras el cobro es COMPLETED y el pedido conserva sus versiones de creación 1 y confirmación 2
- **AND** registrar la historia no añade reservas ni capturas ni modifica stock por sí mismo

#### Scenario: Fallos y recuperación conservan cada paso y su motivo
- **WHEN** se recorren rechazo de reserva, rechazo de pago, ambos timeouts, confirmaciones de compensación, reintentos automáticos, atasco y relanzamiento
- **THEN** cada avance registra el paso correspondiente y el estado posterior, sin presentar un timeout como rechazo definitivo del participante
- **AND** el comienzo de cada compensación queda registrado y el motivo original se conserva hasta el rechazo final
- **AND** la instrumentación no cambia pedidos o stock más allá de los efectos del flujo existente

### Requirement: Historia sin avances ficticios

Repetir un inicio compatible o una respuesta ignorada por el estado, procesar un timeout no elegible o reconstruir el progreso SHALL no crear entradas ni consumir versión de SAGA. Las excepciones existentes de cobro tardío SHALL conservar sus comandos idempotentes; si no cambia el progreso SHALL no inventarse un avance ni confirmación.

#### Scenario: Duplicados y no ops no añaden progreso
- **WHEN** se repiten inicio, reserva, cobro completado o liberación ya aplicados, o se procesa un timeout no vencido
- **THEN** el historial y versiones quedan idénticos; no aparecen nuevos comandos por esos no-ops ni efectos sobre pedido o stock
- **AND** extraer los eventos pendientes una segunda vez o recargar el progreso entrega una colección vacía

#### Scenario: Cobro tardío conserva la anulación sin avance ficticio
- **GIVEN** una compra que pidió cobrar y está RELEASING_STOCK, FAILED o COMPENSATION_STUCK
- **WHEN** recibe una aceptación tardía de cobro
- **THEN** mantiene la solicitud idempotente de anulación prevista, pero no añade un paso PAYMENT_CAPTURED aceptado ni cambia su estado lógico
- **AND** pedido y stock permanecen sin cambios por esa respuesta

#### Scenario: Conflicto de progreso no deja historia parcial
- **WHEN** dos respuestas que cargaron la misma versión compiten por confirmar un avance
- **THEN** solo la ganadora confirma sus pasos y comandos; la perdedora revierte toda su historia
- **AND** al reentregarse la perdedora no duplica los pasos aceptados ni modifica pedido o stock
