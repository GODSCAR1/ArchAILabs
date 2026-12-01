# Spec Delta

## ADDED Requirements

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
