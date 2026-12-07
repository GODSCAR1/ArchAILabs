# Spec Delta

## ADDED Requirements

### Requirement: Recuperación de respuestas tras interrupción del consumo

Pedidos SHALL conservar el progreso confirmado y procesar una aceptación de cobro recibida mientras sus consumidores están detenidos, al reanudarlos antes de procesar el vencimiento. SHALL terminar la compra en COMPLETED y el pedido en PAID sin registrar una nueva solicitud de captura para esa sagaId ni repetir la reserva.

#### Scenario: Reinicio de listeners completa la compra con una única solicitud de captura

- **GIVEN** una compra creada por POST `/api/orders` con respuesta HTTP 202, Location del pedido y ETag `"1"`, que ha reservado stock y alcanzado CAPTURING_PAYMENT con una única solicitud de captura registrada y publicada
- **WHEN** se detienen los consumidores de Pedidos, llega una aceptación contractual del cobro para esa sagaId y se vuelven a arrancar sin haber procesado su vencimiento
- **THEN** mientras están detenidos se conservan CAPTURING_PAYMENT y el pedido PENDING, y al reanudarlos la compra termina COMPLETED y el pedido PAID
- **AND** permanece una única solicitud durable de captura con la misma identidad e importe, existe una sola confirmación del pedido y el stock conserva el descuento de la reserva inicial
