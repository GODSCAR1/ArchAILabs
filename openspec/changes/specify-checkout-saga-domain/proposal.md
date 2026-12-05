# Proposal

## Why

El checkout actual reserva stock al crear el pedido y autoriza el pago en una petición posterior; un rechazo o timeout conserva la reserva y no existe un coordinador recuperable. Los pasos 1 y 2 del lab S22 necesitan fijar primero el contrato completo de la SAGA y probar sus decisiones como dominio puro, sin conectar aún el flujo de producción.

## What Changes

- Especificar la SAGA completa: pasos, compensaciones inversas, plazos, estados, correlación, duplicados, respuestas tardías, recuperación y un escenario por transición.
- Incorporar posteriormente `CheckoutSaga` en `com.codeja.master_acdc.ordering.domain.checkout`, con respuestas y comandos propios del dominio, todos correlacionados por `sagaId`, métodos `on(...)` y `pullCommands()`.
- Modelar `REFUNDING_PAYMENT` y `RELEASING_STOCK`, tres reintentos adicionales por paso, `COMPENSATION_STUCK`, alerta y relanzamiento administrativo.
- Emitir `ConfirmOrder` y `RejectOrder` como comandos locales; la integración futura los aplicará en la misma transacción que el estado de la SAGA, sin estados adicionales de espera.
- Escribir primero tests unitarios por escenario de dominio y ejecutar PIT exclusivamente sobre el paquete nuevo, sin supervivientes en comprobaciones de estado.
- Dejar explícita la equivalencia pedido confirmado = `PAID`, el futuro `REJECTED` tras compensar y el bloqueo semántico del pedido `PENDING`.
- **BREAKING, diferido a integración:** el objetivo completo cambia POST `/api/orders` de 201 a 202 con `Location`, retira POST `/api/orders/{id}/confirmation`, cambia el rechazo de pago de «reintentar conservando reserva» a «compensar y crear otro pedido», y añade `REJECTED`. Este change NO activa esos cambios.

## Capabilities

### New Capabilities

- `checkout-saga`: coordinación del checkout, sus compensaciones y recuperación. La spec distingue el contrato completo objetivo de la aceptación de dominio implementable en este change.

### Modified Capabilities

Ninguna en esta entrega aislada. Las capacidades existentes `ordering`, `order-payment`, `inventory`, `payment-authorizations`, `order-events-contract` y `order-read-models` siguen vigentes para producción. Sus deltas de integración deberán reconciliar expresamente las diferencias descritas en el design; no se sustituyen mediante esta capability nueva.

## Impact

- Implementación prevista: únicamente clases nuevas en `ordering.domain.checkout` y sus tests unitarios; sin modificar `Order`, `OrderStatus`, los servicios actuales, sus callers, fixtures, adaptadores o ensamblado.
- No añade dependencias, tablas, puertos entre contextos ni contratos de transporte. PIT se invocará por CLI con filtros y directorio de informe propios, sin editar `pom.xml` ni Verify.
- La integración futura afecta a Pedidos, Inventario (módulo del mismo proceso, participante por mensajes) y payments-service. Requiere decisiones humanas previas sobre ADR 0021, mapa de contextos, contratos y zonas protegidas.
- Decisiones de Oscar durante esta propuesta: compensar sin ventana de reintento tras rechazo, importe fijado al arrancar, cancelación bloqueada durante la SAGA, tratamiento especial del cobro tardío y recuperación unitaria desde snapshot. H4, H7 y H8 siguen abiertos para sus políticas de negocio generales.

## Non-goals

- Implementar persistencia, migraciones, aplicación, Kafka, outbox, participantes, pasarela, scheduler de timeouts o endpoints.
- Cambiar ahora estados/eventos del pedido, proyecciones, permisos, contratos HTTP o fixtures compartidos.
- Configurar PIT o añadirlo al fast loop mediante archivos protegidos.
- Implementar ventanas de reintento de pago, cancelación durante la SAGA, política de precios/cupones, factura, envíos o devoluciones.
- Tocar `handle-stock-shortage-after-payment`, resolver sus hotspots, editar specs principales o archivar/sincronizar este change.
- Afirmar recuperación real, ausencia real de cobros duplicados o consistencia de stock mediante tests que solo ejercitan el dominio.
