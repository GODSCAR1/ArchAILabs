# Spec Delta

## ADDED Requirements

### Requirement: Transparencia de la aceptación del checkout
El gateway SHALL conservar HTTP 202, cuerpo PENDING, Location y ETag de Pedidos sin esperar el resultado de la compra, inventar identidad de cliente ni repetir la creación.

#### Scenario: Aceptación de compra conserva Location y ETag
- **WHEN** un usuario autenticado solicita POST `/api/orders` y Pedidos responde HTTP 202 con Location `/api/orders/{id}`, ETag `"1"` y su cuerpo JSON
- **THEN** el cliente recibe HTTP 202, ambas cabeceras y el mismo cuerpo; Pedidos recibe una sola petición y conserva Authorization
- **AND** el proxy no añade cambios a pedido ni stock

### Requirement: Compresión negociada entre cliente y servicio
El gateway SHALL no negociar compresión con el servicio de destino en nombre del cliente: SHALL reenviar `Accept-Encoding` y `Content-Encoding` sin descomprimir ni reescribir el ETag, de modo que cliente y servicio acuerden la representación.

#### Scenario: La compresión la negocian cliente y servicio, no el proxy
- **WHEN** un usuario autenticado solicita POST `/api/orders` sin `Accept-Encoding` y Pedidos responde con ETag `"1"`
- **THEN** recibe el cuerpo identity y ETag `"1"`, sin `Content-Encoding`
- **AND** cuando el mismo cliente envía `Accept-Encoding: gzip`, el gateway lo reenvía, Pedidos comprime y recibe `Content-Encoding: gzip`, el cuerpo gzip y ETag `"1--gzip"`, coherentes entre sí

### Requirement: Ruta de confirmación retirada sin lógica en el proxy
El gateway SHALL seguir aplicando su autenticación y reenviar las rutas de pedidos por su grupo existente. SHALL no implementar confirmación ni sustituir el error de la operación retirada.

#### Scenario: Confirmación retirada conserva el rechazo de Pedidos
- **WHEN** un usuario autenticado solicita POST `/api/orders/{id}/confirmation` y Pedidos responde HTTP 404 con type `about:blank`
- **THEN** recibe HTTP 404 con el cuerpo y tipo de contenido originales, con un solo reenvío; pedido y stock no cambian
- **AND** sin bearer el gateway responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, sin reenviar ni modificar pedido o stock
