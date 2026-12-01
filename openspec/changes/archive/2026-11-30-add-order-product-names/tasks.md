# Tasks

## 1. Proveedor de Catálogo

- [x] 1.1 Implementar consulta por UUID con proyección de id, SKU y nombre, sin alterar precios; verificar con tests unitarios y de integración Mongo los escenarios «Productos existentes y ausentes» y «Ningún producto encontrado».
- [x] 1.2 Publicar GET `/internal/catalog/products` y añadir solo los casos nuevos a `CatalogSecurityMatrixIT`; ejecutar esa clase y verificar «Consulta interna sin autenticación», «Consulta interna con token de servicio» y «Consulta interna con roles de usuario».
- [x] 1.3 Generar y copiar el contrato de Catálogo, comprobar compatibilidad con oasdiff y ejecutar `bash ./mvnw -B verify` en `catalog-service/`.

## 2. Consumidor de Pedidos

- [x] 2.1 Implementar puerto y adaptador HTTP en lote, con JWT reenviado y timeouts; verificar con WireMock 200, 4xx de negocio y no esperado, 5xx, lentitud, conexión reiniciada y ausencia de transacción durante la llamada.
- [x] 2.2 Enriquecer solo el detalle autorizado y conservar sus campos y acceso; ejecutar `OrderDetailIT` con «Detalle con nombres actuales», «Producto del pedido inexistente en Catálogo», «Catálogo no disponible en el detalle» y «Detalle ajeno sigue protegido», y tests unitarios del caso de uso y mapper.
- [x] 2.3 Actualizar la relación en `docs/architecture/workspace.dsl`, generar el contrato de Pedidos y verificar compatibilidad con oasdiff y reglas de arquitectura.

## 3. Verificación integrada

- [x] 3.1 Ejecutar los IT añadidos o modificados individualmente y `bash ./verify-quality.sh --fast`; comprobar que todos terminan en verde o documentar el bloqueo real.
