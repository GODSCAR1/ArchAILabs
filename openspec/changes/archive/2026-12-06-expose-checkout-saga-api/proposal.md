# Proposal

## Why

El orquestador del change 4a ya persiste la compra, publica comandos y procesa respuestas, pero HTTP sigue usando reserva en memoria y autorización síncrona. El paso 4 y la adaptación 4 del lab S22 y el ADR 0021 requieren conectar la creación a ese orquestador y retirar el checkout anterior.

## What Changes

- **BREAKING**: POST `/api/orders` pasa de 201 a 202, con `Location: /api/orders/{id}`, cuerpo actual PENDING y ETag `"1"`. Pedido, evento de creación, SAGA y comando de reserva se confirman o revierten juntos.
- Precios y nombres se consultan antes de la transacción; se conserva `CatalogOrderAmountCalculator`, sus descuentos por volumen y COP. El importe queda fijado al crear, sin cupones ni reglas nuevas.
- **BREAKING**: se retira POST `/api/orders/{id}/confirmation`, su decorador y el código de autorización HTTP/intentos que queda sin usuarios; Pagos conserva su API propia y su permiso `order:confirm-own`.
- **BREAKING**: cancelar un PENDING con SAGA, un PAID o un REJECTED devuelve 409 sin efectos. Un PENDING anterior sin SAGA conserva cancelación y liberación transaccionales.
- Se retira `InventoryFacade.reserve` y su cadena exclusiva; se conserva `release`, su listener legado y la reserva HTTP directa de Inventario.
- Deltas MODIFIED solo cuando sus escenarios siguen describiendo lo que ocurre; requisitos obsoletos en REMOVED con Reason/Migration y sustituciones honestas en ADDED. Cada escenario vigente tiene test y `@DisplayName` literal.
- Tareas PERSONA con cambios concretos para guardianes, infraestructura común, contratos y documentación protegida. Este change no autoriza editar esas rutas.
- PERSONA borra el guardián del adaptador de pagos retirado y su línea de protección, y elimina obligatoriamente `shop.payments.*` y su registro de pruebas. Las brechas de identidad/COP y privacidad del log se cubren en un nuevo IT no protegido.

## Capabilities

### New Capabilities

Ninguna: la entrada HTTP se integra en las capacidades existentes y en la capacidad predecesora `checkout-orchestration` de 4a, sin duplicarla.

### Modified Capabilities

- `ordering`: creación aceptada, rechazos asíncronos de stock, precedencia, cancelación, dependencia de precios y lectura por versión.
- `order-payment`: retirada de confirmación/intentos síncronos; cálculo fijado al crear y conservación de traducciones de Catálogo.
- `authorization`: creación 202, retirada de la matriz de confirmación de Pedidos, matrices de cancelación y ruta retirada; permiso de Pagos conservado.
- `inventory`: reserva del pedido por mensajes y rollback aislado de la transacción del participante; liberación legada y reserva directa intactas.
- `order-event-history`: actualizar escenarios existentes a los eventos ya implementados por 4a, ETag y retirada de PAYING del flujo nuevo; no añadir pasos al historial.
- `gateway-edge`: conservar 202, Location, ETag y la respuesta de la ruta retirada sin decisiones de negocio en el proxy.
- `checkout-orchestration`: levantar la desconexión HTTP y retirar la compatibilidad temporal de 4a. Su base está en el delta del change `add-checkout-orchestrator`, todavía sin consolidar; la persona integra 4a antes de este delta.

## Impact

Principalmente `ordering.application`, `ordering.domain.model`, adaptadores web/persistencia/config de ordering y fachada/config de inventory. Afecta tests de ordering, inventory e identity, exportación OpenAPI de raíz y la documentación operativa/arquitectónica. Sin tablas, dependencias, contratos Kafka ni configuración de producción nuevos; sin cambios de código en catalog-service ni payments-service.

Los clientes deben pasar de crear/confirmar a crear/consultar. Un 202 no garantiza reserva ni cobro y la lectura sigue siendo eventualmente consistente. Los PENDING antiguos sin SAGA no se migran ni se convierten en compras nuevas automáticamente.

## Non-goals

Job de timeouts (change 5), prueba de reinicio, historial ampliado, vista de soporte o cliente (change 6), idempotencia HTTP nueva, cancelación con devolución, cupones, impuestos, resolución de H7/H8 y `handle-stock-shortage-after-payment`. No implementar, archivar ni sincronizar specs en esta propuesta.
