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

### Requirement: Publicación interna de disponibilidad
El servicio SHALL aceptar PUT `/internal/catalog/stock` con lista de `{productId, available}` únicamente de un JWT con audiencia `catalog-service` y rol SERVICE. SHALL actualizar e invalidar solo los productos cuyo stock cambió y conservar cacheadas las fichas cuyo stock no cambió. SHALL ignorar los ids de productos desconocidos.

#### Scenario: Proyección de stock autenticada
- **WHEN** SERVICE envía valores actuales de disponibilidad
- **THEN** responde HTTP 204 y las fichas afectadas reflejan los valores recibidos sin cambiar pedido ni stock de origen

#### Scenario: Proyección de stock sin permiso
- **WHEN** un usuario autenticado con un token normal de audiencia de usuario envía una proyección
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedido, stock y disponibilidad proyectada no cambian

#### Scenario: Proyección de stock sin autenticación
- **WHEN** se envía una proyección sin JWT válido
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`; pedido, stock y disponibilidad proyectada no cambian

#### Scenario: Proyección ignora productos desconocidos
- **WHEN** SERVICE publica stock para un producto conocido y otro desconocido
- **THEN** responde HTTP 204, actualiza la disponibilidad del conocido e ignora el desconocido; pedido y stock de origen no cambian

#### Scenario: Cambio de stock en la proyección
- **WHEN** SERVICE publica stock cambiado para un producto y sin cambios para otro, con ambas fichas cacheadas
- **THEN** invalida la ficha modificada y conserva la ficha sin cambios sin volver a MongoDB

#### Scenario: Proyección repetida conserva la ficha cacheada
- **WHEN** SERVICE repite una proyección con el mismo stock después de cachear la ficha
- **THEN** conserva la ficha cacheada sin volver a MongoDB

### Requirement: Publicación periódica de stock de inventario
Inventario SHALL programar ciclos de publicación y enviar el stock actual a Catálogo en cada ciclo.

#### Scenario: El job de inventario publica el stock en cada ciclo
- **WHEN** se ejecutan ciclos programados de reconciliación con stock disponible
- **THEN** cada ciclo envía la disponibilidad actual a Catálogo mediante PUT y conserva el stock de origen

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
Inventario SHALL publicar el stock actual tras confirmaciones y periódicamente publicar por lotes todos sus saldos existentes; un fallo SHALL conservar pendiente la confirmación y el último valor visible hasta el siguiente intento. La publicación repetida SHALL ser idempotente y no modificar el stock de origen.

#### Scenario: Reintento de disponibilidad
- **WHEN** falla la publicación de una confirmación y luego se reintenta correctamente
- **THEN** permanece pendiente hasta el éxito y se refleja el stock actual sin modificar pedido ni stock

#### Scenario: Reconciliación periódica recupera fallo
- **WHEN** falla una publicación periódica y una pasada posterior tiene éxito
- **THEN** se conserva el último valor visible hasta la pasada posterior, que refleja el stock actual
