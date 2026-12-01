# catalog-product-lookup Specification

## Purpose
Permitir a consumidores autorizados consultar en lote los nombres actuales de productos del catálogo.

## Requirements

### Requirement: Consulta interna de productos por identificador
GET `/internal/catalog/products?ids=...` SHALL devolver los productos encontrados con `id`, `sku` y nombre actual, omitiendo los identificadores inexistentes.

#### Scenario: Productos existentes y ausentes
- **WHEN** un usuario autenticado consulta identificadores existentes e inexistentes
- **THEN** responde HTTP 200 con id, sku y nombre actual de los existentes y omite los inexistentes

#### Scenario: Ningún producto encontrado
- **WHEN** un usuario autenticado consulta identificadores inexistentes
- **THEN** responde HTTP 200 con una lista vacía

### Requirement: Seguridad de la consulta interna
La consulta SHALL aplicar la misma política de autenticación y autorización que GET `/internal/catalog/prices`.

#### Scenario: Consulta interna sin autenticación
- **WHEN** una petición anónima consulta productos internos
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`; pedidos y stock no cambian

#### Scenario: Consulta interna con token de servicio
- **WHEN** se consulta con token de servicio válido
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian

#### Scenario: Consulta interna con roles de usuario
- **WHEN** cada rol de usuario autenticado consulta productos internos con su token válido
- **THEN** responde HTTP 200 y pedidos y stock no cambian
