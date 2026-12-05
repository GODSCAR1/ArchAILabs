# catalog-service-integration Specification

## Purpose
Definir la consulta interna de precios y la publicación segura y recuperable de disponibilidad entre servicios.

## Requirements

### Requirement: Consulta interna de precios
El servicio SHALL permitir GET `/internal/catalog/prices?ids=...` a usuarios autenticados con JWT válido de audiencia de usuario y devolver una lista de `{id, sku, amount}` para los productos encontrados; los ids inexistentes no SHALL aparecer.

#### Scenario: Consulta parcial de precios
- **WHEN** un usuario autenticado consulta dos ids, uno existente y otro inexistente
- **THEN** responde HTTP 200 con el precio del existente y omite el otro; pedido y stock no cambian

#### Scenario: Consulta de precios sin autenticación
- **WHEN** se consultan precios sin JWT válido
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`; pedido y stock no cambian

### Requirement: Publicación periódica de stock de inventario
Inventario SHALL conservar ciclos de reconciliación por lotes que registren para publicación el saldo y la versión actuales de todos sus productos. SHALL no incrementar versiones ni modificar saldos o pedidos.

#### Scenario: El job de inventario publica el stock en cada ciclo
- **WHEN** se ejecutan ciclos programados de reconciliación con stock disponible
- **THEN** cada ciclo reencola el saldo y la versión actuales de cada producto para publicación, sin incrementar la versión ni modificar el stock de origen

### Requirement: Identidad de servicio aislada
El sistema SHALL emitir tokens de servicio de vida corta mediante `inventory.api.ServiceTokens`, implementado por Identidad en infraestructura, con el emisor habitual, sujeto `ordering-service`, rol SERVICE y audiencia `catalog-service`, distinta de la audiencia de usuario. Las rutas de usuario protegidas SHALL rechazar esos tokens.

#### Scenario: Token de servicio no accede a pedidos
- **WHEN** SERVICE solicita una ruta protegida de pedidos
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`; pedido y stock no cambian

#### Scenario: Token de servicio no accede como usuario a catálogo
- **WHEN** se utiliza un token de servicio para consultar precios internos o acceder a otra ruta autenticada de usuario de catálogo
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedido y stock no cambian

### Requirement: Disponibilidad inicial de producto
Un producto recién creado SHALL iniciar con disponibilidad visible cero hasta recibir una proyección de stock.

#### Scenario: Producto nuevo comienza sin stock
- **WHEN** un gestor crea un producto válido que nunca ha tenido stock
- **THEN** la creación responde HTTP 201 y su disponibilidad inicial es cero; pedido y stock de Inventario no cambian

### Requirement: Recuperación de la disponibilidad proyectada
Inventario SHALL mantener pendientes las publicaciones hasta la confirmación del broker; el relay SHALL reintentar sin modificar saldos o pedidos. Un fallo SHALL conservar el último valor visible hasta el siguiente intento. La reconciliación periódica SHALL poder reencolar el estado actual.

#### Scenario: Reintento de disponibilidad
- **WHEN** falla el envío de un evento y luego el relay lo reintenta correctamente
- **THEN** el evento permanece pendiente hasta el éxito y Catálogo refleja el saldo actual sin modificar pedido ni stock

#### Scenario: Reconciliación periódica recupera fallo
- **WHEN** falla una publicación periódica y una pasada posterior tiene éxito
- **THEN** se conserva el último valor visible hasta la pasada posterior, que refleja el saldo actual

### Requirement: Proyección de disponibilidad por eventos
Catálogo SHALL consumir `StockLevelChanged` y actualizar disponibilidad y `stockVersion` conjuntamente solo con una versión mayor que la guardada. SHALL invalidar solo fichas cuyo saldo cambió, conservar las demás e ignorar productos desconocidos sin crearlos.

#### Scenario: Proyección de stock por evento
- **WHEN** llega un saldo válido para un producto existente con versión superior
- **THEN** disponibilidad y versión se actualizan conjuntamente y su ficha refleja el saldo, sin cambiar pedido ni stock de origen

#### Scenario: Versión vieja no pisa una nueva
- **GIVEN** una disponibilidad proyectada de 3 y versión 8
- **WHEN** llega un saldo 9 con versión 7
- **THEN** se conservan saldo 3, versión 8 y la ficha cacheada; pedido y stock de origen no cambian

#### Scenario: Proyección repetida conserva la ficha cacheada
- **WHEN** se consume de nuevo un evento con la misma versión después de cachear la ficha
- **THEN** disponibilidad y versión no cambian y la ficha permanece cacheada

#### Scenario: Dos consumidores compiten por el mismo producto
- **WHEN** llegan concurrentemente versiones 7 y 8 para el mismo producto
- **THEN** el estado final contiene el saldo de la versión 8 y la versión 8; nunca se mezclan saldo y versión de mensajes distintos

#### Scenario: Proyección ignora productos desconocidos
- **WHEN** se consumen eventos para un producto conocido y otro desconocido
- **THEN** se aplica el conocido e ignora el desconocido sin crear un producto incompleto ni cambiar pedido o stock de origen

### Requirement: Retirada de la publicación HTTP de stock
El servicio SHALL retirar `PUT /internal/catalog/stock` del contrato HTTP y SHALL no permitir escritura de disponibilidad por esa ruta. Las llamadas anónimas SHALL recibir HTTP 401 y las autenticadas con audiencias actualmente aceptadas SHALL recibir HTTP 403, incluido SERVICE.

#### Scenario: Ruta de stock retirada rechaza identidad de servicio
- **WHEN** SERVICE llama a `PUT /internal/catalog/stock`
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedido, stock, disponibilidad y caché no cambian

#### Scenario: Ruta de stock retirada exige autenticación
- **WHEN** se llama a `PUT /internal/catalog/stock` sin JWT válido
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized` y conserva `WWW-Authenticate`; pedido, stock, disponibilidad y caché no cambian
