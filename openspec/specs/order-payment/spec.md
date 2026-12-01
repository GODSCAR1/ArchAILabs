# order-payment Specification

## Purpose
Permitir el pago idempotente de pedidos propios y propagar de forma recuperable el stock confirmado al catálogo.

## Requirements

### Requirement: Confirmación y autorización del pago
El sistema SHALL permitir POST `/api/orders/{id}/confirmation` para un pedido propio PENDING con `order:confirm-own`, reservando el estado PAYING antes de solicitar autorización. Una autorización aceptada SHALL finalizar en PAID y registrar un evento de confirmación en la misma transacción.

#### Scenario: Pago autorizado confirma pedido y proyecta stock
- **WHEN** el propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** responde HTTP 200 con id, status PAID y líneas, sin customerId; existe exactamente un evento de confirmación y el stock reservado no cambia
- **AND** el catálogo refleja el stock actual en un máximo de 5 segundos en la prueba de integración

#### Scenario: Pedido no pendiente no inicia pago
- **WHEN** el propietario confirma un pedido PAYING, PAID o CANCELLED
- **THEN** responde HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-confirmable`; pedido y stock no cambian y no se solicita autorización

#### Scenario: Pedido ajeno o inexistente no inicia pago
- **WHEN** un cliente confirma un pedido ajeno o inexistente
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian y no se solicita autorización

#### Scenario: Fallo al registrar confirmación revierte ambos cambios
- **WHEN** la pasarela autoriza pero falla el registro del evento de confirmación, mediante un spy del puerto de outbox compartido en `IntegrationTest`
- **THEN** no se confirma la transición a PAID ni se registra evento; el stock no cambia y el pedido permanece PAYING

### Requirement: Importe fijado
El sistema SHALL calcular el importe con precios actuales sin cache al primer intento, fijarlo junto con PAYING y reutilizarlo en todos los intentos.

#### Scenario: Precio cambia antes del primer intento
- **WHEN** cambia el precio después de crear el pedido y su propietario lo confirma por primera vez
- **THEN** responde HTTP 200 si se autoriza y el importe corresponde al precio actual; el stock reservado no cambia

### Requirement: Idempotencia por intento
El sistema SHALL usar `order-<uuid>-<intento>` como clave, con un contador persistido en `orders` inicializado a 0. SHALL incrementar el contador solo al registrar un `DECLINED` definitivo; tras 5xx o timeout SHALL conservar contador y clave. La pasarela SHALL garantizar como máximo un cobro por clave y devolver el resultado de una autorización previa.

#### Scenario: Reintento tras error conserva importe y clave
- **WHEN** una autorización devuelve 500, cambia el precio y el propietario reintenta
- **THEN** la primera respuesta es HTTP 502 con type `https://api.master-acdc.dev/problems/payment-unavailable`, conserva PENDING y stock; ambas solicitudes de pago usan la misma clave y el mismo importe y existe como máximo un cobro

#### Scenario: Nuevo intento tras rechazo usa otra clave
- **GIVEN** la pasarela devuelve `DECLINED` para el primer intento y el precio cambia después
- **WHEN** el propietario vuelve a confirmar y la pasarela autoriza
- **THEN** la nueva solicitud usa una clave distinta y el importe fijado en el primer intento; el pedido termina PAID

#### Scenario: Falta precio de un producto
- **WHEN** no existe precio actual para una línea al primer intento de confirmación
- **THEN** responde HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable`; el pedido sigue PENDING, el stock no cambia y no se solicita autorización

### Requirement: Fallos de autorización controlados
El sistema SHALL devolver el pedido PAYING a PENDING tras rechazo, error 5xx o timeout de la pasarela, sin reintento automático y sin modificar el stock ni emitir confirmación.

#### Scenario: Pago rechazado conserva reserva
- **WHEN** la pasarela rechaza el pago
- **THEN** responde HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined`; el pedido sigue PENDING y el stock no cambia

#### Scenario: Error de pasarela conserva reserva
- **WHEN** la pasarela responde 500
- **THEN** responde HTTP 502 con type `https://api.master-acdc.dev/problems/payment-unavailable`; el pedido sigue PENDING y el stock no cambia

#### Scenario: Timeout de pasarela conserva reserva
- **WHEN** la pasarela tarda claramente más que el timeout corto configurado para la prueba
- **THEN** responde HTTP 504 con type `https://api.master-acdc.dev/problems/payment-timeout` antes del timeout más un margen; el pedido sigue PENDING y el stock no cambia

### Requirement: Entrega recuperable de confirmación
El sistema SHALL procesar las confirmaciones pendientes al menos una vez y aplicar al catálogo el stock actual, actualizando e invalidando solo los productos cuyo stock cambió; una confirmación repetida con el mismo stock no SHALL forzar otra invalidación. Un fallo SHALL dejar el evento para otro intento. Una invalidación perdida la corrige el TTL de L2 (hasta 11 minutos). Relay y reconciliación pueden escribir fuera de orden; manda la siguiente proyección del stock actual.

#### Scenario: Confirmación repetida es idempotente
- **WHEN** la misma confirmación se procesa dos veces sin cambios adicionales de inventario
- **THEN** el stock proyectado es idéntico al stock actual y no hay descuento adicional

#### Scenario: Fallo de proyección se recupera
- **WHEN** falla la proyección y posteriormente vuelve a estar disponible
- **THEN** la confirmación sigue pendiente hasta procesarse correctamente y termina reflejando el stock actual

### Requirement: Indisponibilidad de precios del catálogo
Si el servicio de precios falla o no responde a tiempo antes de fijar el importe, el sistema SHALL responder 503 con `Retry-After` y un problema propio de Pedidos, sin iniciar el intento de cobro ni modificar pedido o stock.

#### Scenario: Catálogo falla al consultar precios
- **WHEN** la consulta inicial de precios recibe un error 5xx o una conexión reiniciada
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro

#### Scenario: Catálogo tarda demasiado en responder
- **WHEN** la consulta inicial de precios tarda 3 segundos
- **THEN** responde antes de 2,5 segundos con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro

#### Scenario: Falta precio en la respuesta del catálogo
- **WHEN** la respuesta de precios no incluye una línea del pedido
- **THEN** responde HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro

### Requirement: Traducción de fallos de precios por estado y tipo
El sistema SHALL distinguir producto desconocido, fallo de integración e indisponibilidad del catálogo usando el estado HTTP y el `type` del problema, nunca su `detail`. Un 404 solo SHALL significar producto desconocido si contiene el type `https://api.master-acdc.dev/problems/product-not-found`. El rechazo SHALL conservar pedido, contador y stock, sin fijar importe ni iniciar autorización.

#### Scenario: Precios disponibles permiten confirmar
- **WHEN** el catálogo devuelve HTTP 200 con todos los precios solicitados y la pasarela autoriza
- **THEN** la confirmación responde HTTP 200 con el pedido PAID y el importe calculado con esos precios; conserva el stock reservado

#### Scenario: Producto omitido conserva el rechazo de precio existente
- **WHEN** el catálogo omite una línea solicitada en su respuesta HTTP 200 al primer intento de confirmación
- **THEN** la confirmación conserva HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable`, el resultado «UnknownProduct» de la tabla del lab; pedido PENDING, contador y stock no cambian, no fija importe ni solicita autorización

#### Scenario: Producto desconocido comunicado por catálogo
- **WHEN** el catálogo devuelve HTTP 404 con type `https://api.master-acdc.dev/problems/product-not-found` al obtener los precios del primer intento
- **THEN** la confirmación responde HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable`; pedido PENDING, contador y stock no cambian, no fija importe ni solicita autorización

#### Scenario: Error de cliente inesperado no es indisponibilidad
- **WHEN** el catálogo devuelve un 4xx distinto del 404 de producto conocido, incluido un 404 con type desconocido, ausente o ilegible
- **THEN** la confirmación responde HTTP 500 con type `https://api.master-acdc.dev/problems/catalog-call-failed` y sin `Retry-After`; registra un error seguro y conserva pedido PENDING, contador y stock, sin fijar importe ni solicitar autorización

#### Scenario: El detalle remoto no decide la traducción
- **WHEN** cambia únicamente el `detail` de un 404 de producto conocido o de un 4xx inesperado
- **THEN** la confirmación mantiene respectivamente HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable` o HTTP 500 con type `https://api.master-acdc.dev/problems/catalog-call-failed`; pedido PENDING, contador y stock siguen sin cambios, sin fijar importe ni autorizar

### Requirement: Indisponibilidad acotada del catálogo
El sistema SHALL responder HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1` ante 5xx, timeout o conexión reiniciada al consultar precios. SHALL no iniciar autorización ni fijar importe y SHALL conservar pedido PENDING, contador y stock. Un retraso remoto de 3 segundos SHALL terminar en menos de 2,5 segundos.

#### Scenario: Error de servidor del catálogo conserva reserva
- **WHEN** el catálogo devuelve HTTP 500 o 503 al consultar precios
- **THEN** la confirmación responde HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1`; pedido PENDING, contador y stock no cambian, sin importe fijado ni autorización

#### Scenario: Retraso de catálogo se corta antes de dos segundos y medio
- **WHEN** el catálogo retrasa 3 segundos su respuesta de precios
- **THEN** la confirmación responde en menos de 2,5 segundos con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1`; conserva pedido PENDING, contador y stock, sin fijar importe ni autorizar

#### Scenario: Conexión reiniciada de catálogo conserva reserva
- **WHEN** se reinicia la conexión al consultar precios
- **THEN** la confirmación responde HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1`; conserva pedido PENDING, contador y stock, sin fijar importe ni autorizar

### Requirement: Motivo de rechazo restringido a diagnóstico seguro
El sistema SHALL conservar internamente el motivo conocido de los rechazos HTTP 402 y 409 de pagos mediante el estado HTTP y un conjunto cerrado de types en logs seguros. SHALL no exponer motivos remotos ni reglas de riesgo en la respuesta pública ni registrar `detail`, cuerpos, cabeceras o credenciales. El rechazo público SHALL seguir siendo HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined`.

#### Scenario: Rechazos de pagos conservan diagnóstico sin exponerlo
- **WHEN** pagos devuelve HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined` o HTTP 409 con type `https://api.master-acdc.dev/problems/idempotency-conflict`
- **THEN** se registra solo el estado y type permitido, sin contenido privado; la confirmación responde HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined`, vuelve a PENDING, conserva importe y stock y solo incrementa el contador según la regla de rechazo definitivo

#### Scenario: Conexión reiniciada de pagos permite reintentar
- **WHEN** se reinicia la conexión durante la autorización
- **THEN** la confirmación responde HTTP 502 con type `https://api.master-acdc.dev/problems/payment-unavailable`, sin reintento automático; vuelve a PENDING, conserva importe, clave, contador y stock y no emite confirmación

### Requirement: Llamadas remotas sin transacción de base de datos
El sistema SHALL consultar precios, autorizar pagos y publicar stock desde confirmaciones pendientes o reconciliación sin mantener activa una transacción de base de datos durante la llamada remota. SHALL conservar el registro atómico de pedido confirmado y evento y la entrega recuperable de confirmaciones.

#### Scenario: Confirmación libera transacciones antes de solicitar precios y pago
- **WHEN** el propietario confirma un pedido y los servicios remotos responden correctamente
- **THEN** las consultas remotas ocurren sin transacción de base de datos activa; responde HTTP 200 con pedido PAID, registra confirmación e identifica un único intento, sin cambiar el stock reservado

### Requirement: Registro seguro de fallos de publicación de stock
El relay de confirmaciones y `StockReconciliationJob` SHALL registrar los fallos HTTP de publicación de stock solo con el estado HTTP y el `type` del ProblemDetail si existe. SHALL no registrar el cuerpo remoto ni el mensaje de `RestClientResponseException`, y SHALL conservar la recuperación existente sin desactivar logs ni modificar el manejador global de tareas programadas para ocultar el fallo.

#### Scenario: Fallos de publicación de stock no registran el cuerpo remoto
- **WHEN** la publicación de stock del relay de confirmaciones o de `StockReconciliationJob` recibe una respuesta HTTP 4xx o 5xx con `type` y un marcador sintético en el cuerpo
- **THEN** el registro contiene el estado HTTP y el `type`, pero no el marcador ni el cuerpo o mensaje de la excepción HTTP

### Requirement: Recuperación de confirmación tras caída de catálogo
El sistema SHALL permitir reintentar por el gateway la confirmación que falló por catálogo caído cuando este se recupere, sin reiniciar Pedidos ni reservar stock otra vez. La proyección pendiente SHALL poder converger al stock actual.

#### Scenario: Catálogo caído se recupera sin reiniciar pedidos
- **WHEN** el catálogo está parado y el propietario confirma por el gateway un pedido sin importe fijado
- **THEN** recibe HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1`; el pedido sigue PENDING y stock, contador e importe permanecen sin cambios
- **AND** tras arrancar catálogo, reintentar responde HTTP 200 con PAID y una autorización efectiva; el stock no se reserva de nuevo y la proyección termina reflejando el valor actual
