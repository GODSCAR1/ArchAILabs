# Spec Delta

## MODIFIED Requirements

### Requirement: Indisponibilidad de precios del catálogo
Si los precios fallan antes de crear, el sistema SHALL responder HTTP 503 con Retry-After `1` y type `https://api.master-acdc.dev/problems/catalog-unavailable`. SHALL no crear pedido ni compra ni modificar stock ni solicitar cobro.

#### Scenario: Catálogo falla al consultar precios
- **WHEN** POST `/api/orders` encuentra 5xx o conexión reiniciada al consultar precios
- **THEN** responde HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido, compra o comandos y stock no cambia

#### Scenario: Catálogo tarda demasiado en responder
- **WHEN** los precios retrasan su respuesta 3 segundos durante POST `/api/orders`
- **THEN** responde antes de 2,5 segundos con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra ni cambia stock

#### Scenario: Falta precio en la respuesta del catálogo
- **WHEN** los precios no incluyen una línea de POST `/api/orders`
- **THEN** responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`; no crea pedido ni compra ni modifica stock ni solicita cobro

## ADDED Requirements

### Requirement: Importe fijado al crear la compra
El sistema SHALL fijar el importe al crear con precios actuales, sin cache, descuentos por volumen existentes y COP. La compra SHALL conservarlo aunque cambien precios después, sin introducir cupones, impuestos ni promociones nuevas. Sin precio de alguna línea SHALL rechazar antes de crear.

#### Scenario: El precio queda fijado al crear aunque cambie antes del cobro
- **GIVEN** un precio que cambió antes de crear y vuelve a cambiar tras la aceptación
- **WHEN** CUSTOMER crea y después progresa el cobro por mensajes
- **THEN** POST `/api/orders` responde HTTP 202 con Location y la captura usa el importe fijado al crear y COP, no el precio posterior
- **AND** crear no modifica stock; reserva y cobro siguen el flujo asíncrono

#### Scenario: Precio ausente impide crear el pedido
- **WHEN** CUSTOMER solicita POST `/api/orders` y falta el precio de una línea
- **THEN** responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`
- **AND** no crea pedido, compra ni comandos y conserva todos los pedidos y stocks anteriores

### Requirement: Traducción de fallos de precios durante la creación
El sistema SHALL distinguir producto desconocido, integración e indisponibilidad por estado HTTP y type, nunca por detail. Solo 404 con type `https://api.master-acdc.dev/problems/product-not-found` SHALL traducirse como precio ausente. Un rechazo SHALL no crear pedido, compra ni comandos y SHALL conservar stock.

#### Scenario: Precios disponibles permiten crear la compra
- **WHEN** Catálogo devuelve todos los precios durante POST `/api/orders`
- **THEN** responde HTTP 202 con Location y PENDING, fijando el importe; no reserva ni cobra síncronamente

#### Scenario: Producto omitido conserva el rechazo de precio existente
- **WHEN** Catálogo omite un producto solicitado en HTTP 200 durante la creación
- **THEN** POST `/api/orders` responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`; no crea pedido ni compra ni cambia stock

#### Scenario: Producto desconocido comunicado por catálogo
- **WHEN** Catálogo responde HTTP 404 con type `https://api.master-acdc.dev/problems/product-not-found` al crear
- **THEN** POST `/api/orders` responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`; no crea pedido ni compra ni cambia stock

#### Scenario: Error de cliente inesperado no es indisponibilidad
- **WHEN** los precios devuelven otro 4xx, incluido 404 con type desconocido, ausente o ilegible
- **THEN** POST `/api/orders` responde HTTP 500, type `https://api.master-acdc.dev/problems/catalog-call-failed`, sin Retry-After; no crea pedido ni compra ni cambia stock
- **AND** el diagnóstico no contiene cuerpos remotos ni datos privados

#### Scenario: El detalle remoto no decide la traducción
- **WHEN** solo cambia detail en 404 de producto conocido o en otro 4xx inesperado
- **THEN** POST `/api/orders` conserva respectivamente HTTP 422/type `https://api.master-acdc.dev/problems/payment-price-unavailable` o HTTP 500/type `https://api.master-acdc.dev/problems/catalog-call-failed`
- **AND** no crea pedido ni compra ni cambia stock; no expone ni registra detail remoto

### Requirement: Fallos de precios sin compras parciales
Los 5xx, timeouts y conexiones reiniciadas de precios SHALL producir HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y Retry-After `1`, sin pedido, compra, comandos ni cambios de stock. Un retraso remoto de 3 segundos SHALL cortarse antes de 2,5 segundos.

#### Scenario: Error de servidor de Catálogo no crea pedido ni SAGA
- **WHEN** los precios devuelven HTTP 500 o 503 durante la creación
- **THEN** POST `/api/orders` responde HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; los pedidos y reservas anteriores se conservan, sin pedido ni compra nuevos ni cambios de stock

#### Scenario: Retraso de catálogo se corta antes de dos segundos y medio
- **WHEN** los precios retrasan 3 segundos su respuesta
- **THEN** POST `/api/orders` responde en menos de 2,5 segundos con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra ni cambia stock

#### Scenario: Conexión reiniciada de Catálogo no crea pedido ni SAGA
- **WHEN** la conexión de precios se reinicia al crear
- **THEN** POST `/api/orders` responde HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; conserva pedidos y reservas anteriores, sin compra nueva ni cambios de stock

### Requirement: Lecturas de preparación fuera de transacción
El sistema SHALL consultar precios y nombres antes de abrir la transacción de creación. SHALL confirmar atómicamente pedido, evento, compra y comando inicial. SHALL no solicitar autorización HTTP a Pagos.

#### Scenario: Precios y nombres se consultan antes de la transacción de creación
- **WHEN** CUSTOMER crea con precios y nombres accesibles
- **THEN** POST `/api/orders` responde HTTP 202 con Location; las consultas remotas ocurren sin transacción abierta y las escrituras se confirman juntas
- **AND** no llama a autorización HTTP ni modifica stock en esa transacción

### Requirement: Recuperación de creación tras caída de Catálogo
Una creación rechazada por precios indisponibles SHALL poder repetirse por el gateway tras la recuperación sin reiniciar Pedidos. El intento rechazado SHALL no dejar pedido, compra, reserva ni cobro.

#### Scenario: Catálogo caído se recupera sin reiniciar pedidos
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y repite tras recuperarlo
- **THEN** recibe primero HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y Retry-After `1`, sin pedido, compra ni cambios de stock
- **AND** la repetición responde HTTP 202 con Location e inicia una sola compra, sin llamada de autorización HTTP

### Requirement: Identidad económica y privacidad del pago orquestado
La captura de una compra aceptada SHALL usar sagaId como clave, pedido, importe fijado y COP, sin JWT, email ni datos personales. El procesamiento de un rechazo SHALL no registrar esos datos ni el cuerpo remoto; SHALL aplicar la compensación existente sin inventar un diagnóstico obligatorio nuevo.

#### Scenario: La captura usa sagaId e importe fijado en COP sin datos privados
- **WHEN** un cliente crea con POST `/api/orders` y se acepta la reserva por mensajes
- **THEN** la creación responde HTTP 202 con Location y se publica una única captura con clave sagaId, pedido, importe fijado y COP
- **AND** el mensaje y sus cabeceras no contienen JWT, email ni datos personales; no hay autorización HTTP ni segunda reserva

#### Scenario: El rechazo de cobro no filtra datos privados al log
- **GIVEN** una compra creada con HTTP 202 y un rechazo contractual con campos adicionales que contienen marcadores privados
- **WHEN** se procesa el rechazo y termina la liberación de la reserva
- **THEN** el pedido queda REJECTED y la compra FAILED con motivo PAYMENT_DECLINED; el stock vuelve al inicial
- **AND** los logs no contienen los marcadores, JWT, email ni cuerpo del mensaje, ni se solicita otra captura

## REMOVED Requirements

### Requirement: Importe fijado
**Reason**: El primer intento de confirmación HTTP deja de existir; el importe se fija al crear.
**Migration**: Usar Importe fijado al crear la compra, con el cálculo actual y COP.

### Requirement: Traducción de fallos de precios por estado y tipo
**Reason**: Su escenario de confirmación HTTP ya no existe.
**Migration**: Usar Traducción de fallos de precios durante la creación; conservar la traducción por estado/type y no por detail.

### Requirement: Indisponibilidad acotada del catálogo
**Reason**: Los escenarios de conservar una reserva durante la confirmación ya no describen la creación.
**Migration**: Usar Fallos de precios sin compras parciales, con los mismos límites de tiempo y errores sin pedido ni SAGA nuevos.

### Requirement: Llamadas remotas sin transacción de base de datos
**Reason**: Se retiran la confirmación HTTP y su llamada remota a Pagos.
**Migration**: Usar Lecturas de preparación fuera de transacción para precios/nombres; los efectos remotos del checkout viajan por mensajes.

### Requirement: Recuperación de confirmación tras caída de catálogo
**Reason**: No existe una confirmación HTTP que reintentar.
**Migration**: Usar Recuperación de creación tras caída de Catálogo; el intento rechazado no crea pedido ni SAGA.

### Requirement: Confirmación y autorización del pago
**Reason**: SHALL retirarse la confirmación HTTP separada; el cobro y la confirmación local los coordina la compra iniciada al crear.
**Migration**: Crear con POST `/api/orders` y consultar Location; el éxito posterior es PAID, sin PAYING intermedio nuevo.

### Requirement: Idempotencia por intento
**Reason**: SHALL desaparecer la clave de autorización por número de intento y el reintento HTTP de confirmación.
**Migration**: La identidad económica y la deduplicación ya pertenecen a sagaId y a los participantes existentes; un segundo POST de creación no es una repetición idempotente.

### Requirement: Fallos de autorización controlados
**Reason**: SHALL retirarse la traducción del resultado remoto de autorización a la respuesta de confirmación HTTP.
**Migration**: El rechazo de cobro compensa por mensajes y termina REJECTED según 4a; errores y timeouts HTTP de autorización ya no forman parte del checkout público.

### Requirement: Motivo de rechazo restringido a diagnóstico seguro
**Reason**: SHALL retirarse el diagnóstico exclusivo del cliente de autorización HTTP de ordering, no las garantías de privacidad.
**Migration**: Se conservan contratos y diagnóstico seguro del participante; la API HTTP propia de Pagos no se retira.
