# api-contracts Specification

## Purpose
Permitir a los consumidores conocer y verificar los contratos HTTP de Pedidos, Catálogo y Pagos, detectando diferencias respecto del servicio y cambios incompatibles antes de su integración.

## Requirements

### Requirement: Contrato reproducible por servicio

Cada servicio HTTP de negocio SHALL proporcionar un contrato generado desde su API real durante su verificación de integración. El contrato SHALL coincidir con el publicado para ese servicio y ser idéntico entre ejecuciones independientes, sin depender de puertos temporales ni del orden incidental de propiedades.

#### Scenario: Exportación de los tres servicios
- **GIVEN** la documentación habilitada exclusivamente para las pruebas
- **WHEN** se solicita GET `/v3/api-docs.yaml` en Pedidos, Catálogo y Pagos, con credenciales válidas donde se requieran
- **THEN** cada servicio responde HTTP 200 con un documento que describe su API y produce su propio contrato generado
- **AND** no se añade ninguna excepción pública de seguridad ni se modifican pedidos o stock

#### Scenario: Contrato idéntico entre ejecuciones independientes
- **WHEN** se generan los contratos en dos ejecuciones independientes con puertos temporales diferentes
- **THEN** los documentos de cada servicio son idénticos byte a byte y coinciden con su contrato publicado

### Requirement: Representaciones de respuesta explícitas

El contrato SHALL declarar representaciones concretas, sin comodines. Las respuestas JSON SHALL declarar `application/json`; los errores existentes SHALL conservar su formato y las descargas binarias su representación. Declarar JSON SHALL limitar la negociación a representaciones compatibles, sin cambiar el resultado de peticiones compatibles.

#### Scenario: Consulta de precios con representación compatible
- **GIVEN** un producto con precio disponible y credenciales válidas
- **WHEN** se consulta GET `/internal/catalog/prices` con su identificador y `Accept: application/json`
- **THEN** responde HTTP 200 con la lista JSON y los mismos valores de `id`, `sku` y `amount`
- **AND** omitir `Accept` o aceptar `*/*` conserva ese resultado

#### Scenario: Descarga conserva representación binaria
- **GIVEN** un export existente y un administrador autenticado
- **WHEN** solicita GET `/api/admin/exports` con su nombre y `Accept: application/octet-stream`
- **THEN** responde HTTP 200 con `application/octet-stream` y los bytes originales
- **AND** no modifica archivos, pedidos ni stock

#### Scenario: Negociación incompatible no ejecuta la operación
- **GIVEN** credenciales y entrada válidas para una operación JSON
- **WHEN** la petición exige exclusivamente una representación incompatible mediante `Accept`
- **THEN** responde HTTP 406 antes de ejecutar la operación; no se introduce un nuevo error de negocio
- **AND** no se exige un cuerpo no negociable; si existe ProblemDetail estándar su type es `about:blank`
- **AND** pedidos y stock permanecen sin cambios y no se autoriza ningún pago

### Requirement: Propiedades necesarias para los consumidores

El contrato SHALL identificar como requeridas las propiedades de respuesta cuya presencia garantiza la API y necesitan los consumidores. La respuesta de precios de Catálogo SHALL declarar `amount` requerido y numérico. La documentación de obligatoriedad SHALL no añadir validaciones de entrada ni eliminar la posibilidad de valores nulos que ya forman parte del contrato.

#### Scenario: Importe obligatorio en la respuesta de precios
- **WHEN** se inspecciona el contrato de la respuesta HTTP 200 de GET `/internal/catalog/prices`
- **THEN** cada elemento de la lista declara `amount` en sus propiedades requeridas y como valor numérico
- **AND** refleja también las propiedades garantizadas `id` y `sku`
