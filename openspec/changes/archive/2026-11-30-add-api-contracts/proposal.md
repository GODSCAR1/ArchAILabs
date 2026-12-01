# Proposal

## Why

El paso 7 del lab S23 ya dispone de infraestructura protegida para validar contratos, pero aún no hay exportación ni contratos versionados. Se necesita detectar tanto deriva entre código y contrato como roturas de los consumidores, especialmente la desaparición del importe que Pedidos obtiene de Catálogo.

## What Changes

- Exportar el contrato de los tres servicios con controladores durante sus pruebas de integración, con documentación habilitada solo en tests y sin nuevos contextos de integración.
- Generar documentos deterministas y versionarlos mediante copia del generado, nunca mediante edición manual.
- Declarar tipos de respuesta concretos y campos de respuesta requeridos, incluido `amount` en la consulta interna de precios.
- Reutilizar sin modificaciones el gate existente: igualdad con el generado, diseño y compatibilidad con la base versionada. Son comprobaciones del pipeline protegido, no requisitos de API del delta; su aceptación manual se documenta en la sección Contratos de `docs/lab-s23.md`.
- **BREAKING, limitado a negociación:** declarar JSON explícitamente puede rechazar peticiones con `Accept` incompatible que antes alcanzaban el controlador. Se incluye ese efecto en el delta; no se cambian cuerpos, estados de negocio, permisos ni errores existentes. La descarga de exports conserva su representación binaria.
- Documentar una prueba negativa reversible del gate y la política de evolución compatible en `AGENTS.md`.

## Capabilities

### New Capabilities

- `api-contracts`: exportación reproducible de los contratos HTTP, representaciones explícitas, negociación de contenido y propiedades requeridas de respuesta. Cada escenario del delta tendrá un test Java con su `@DisplayName` exacto; el gate de compatibilidad permanece fuera del delta.

### Modified Capabilities

Ninguna. Se preservan las obligaciones existentes de `api-security` y `admin-exports`; la política explícita de negociación se incorpora a `api-contracts`.

## Impact

- Raíz (ordering-service), `catalog-service` y `payments-service`: adaptadores web y sus DTO, configuración exclusivamente de tests y nuevos IT de exportación.
- Nuevos contratos: `api/openapi.yaml`, `catalog-service/api/openapi.yaml` y `payments-service/api/openapi.yaml`.
- Documentación: `AGENTS.md` y sección Contratos de `docs/lab-s23.md`.
- No se añaden dependencias ni se modifican los POM, propiedades de producción, seguridad, matrices, bases compartidas de integración, reglas de análisis ni `verify-quality.sh`.
- Prerrequisito humano para la prueba negativa: un `HEAD` que contenga el primer contrato válido de Catálogo. Hoy no hay contratos versionados; no se puede afirmar una comparación contra `HEAD` antes de esa incorporación. El agente no hará commits.
- Pagos no activa el perfil `test`: se propone configuración de test para su perfil predeterminado sin modificar su base protegida. Si no permite habilitar la documentación de forma aislada, se detendrá la implementación y se pedirá intervención humana.

## Non-goals

- Implementar en este flujo de propuesta, publicar documentación en ejecución normal o añadir Swagger UI.
- Contrato agregado del gateway, generación de clientes, nuevos endpoints de negocio o cambios de persistencia.
- Corregir deuda ajena al contrato, debilitar caracterización o reglas, archivar o sincronizar especificaciones.
- Automatizar commits o simular una salida del gate que todavía no se ha ejecutado.
