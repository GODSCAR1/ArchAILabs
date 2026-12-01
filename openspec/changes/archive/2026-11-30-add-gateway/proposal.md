# Proposal

## Why

La separación de Catálogo y Pagos necesita una frontera HTTP común que autentique las peticiones sin trasladar el dominio al borde. El paso 4 del lab S23 y el ADR 0017 §8 fijan esa puerta de entrada y la eliminación de identidad aportada por cabeceras externas.

## What Changes

- Completar `gateway/` como aplicación independiente sin dominio, con rutas explícitas hacia los tres servicios y sin exposición de `/internal/**` ni `/.well-known/**`.
- Validar JWT de usuario, mantener públicas únicamente las combinaciones de método y ruta solicitadas y delegar permisos, propiedad del objeto y revocación en los servicios.
- Limitar pedidos por sujeto y login por IP del socket, con estado local a una instancia.
- Descartar cabeceras externas de identidad sin alterar `Authorization`, cookies ni la cabecera CSRF.
- Conservar estado y cuerpo de respuestas de los servicios; traducir timeout y conexión fallida a problemas HTTP 504 y 503.
- Añadir pruebas de proxy, matriz de seguridad y aislamiento arquitectónico, instrucciones del directorio y evidencias en la documentación del laboratorio.

## Capabilities

### New Capabilities

- `gateway-edge`: frontera HTTP externa, autenticación, rutas, limitación de peticiones, saneamiento de identidad y transparencia de errores.

### Modified Capabilities

Ninguna. `api-security` sigue describiendo la seguridad de los servicios: el gateway no sustituye su CSRF, permisos ni operaciones. El alcance solicitado no publica `/api/categories/**` ni las operaciones Basic del servicio; esta diferencia queda explícita y no modifica esas especificaciones.

## Impact

- Código y pruebas nuevos en `gateway/`, paquete raíz `com.codeja.master_acdc` y producción bajo `com.codeja.master_acdc.gateway`.
- Se reutilizan las dependencias, destinos, rutas sin limitación y timeouts de los archivos protegidos `gateway/pom.xml` y `gateway/src/main/resources/application.yaml`, sin editarlos.
- La ventana actual autoriza únicamente crear la base de integración, la matriz y la regla arquitectónica en las tres rutas exactas enumeradas en `.acdc/protected-window.txt`; no autoriza tocar guardianes existentes.
- Actualizaciones documentales previstas: `gateway/AGENTS.md`, sección gateway de `docs/lab-s23.md` y cambios mínimos de contenedor/relaciones con evidencia en `docs/architecture/workspace.dsl`.
- No se cambian servicios, persistencia ni puertos entre bounded contexts (ADR 0013 y ADR 0014). La exposición de puertos en despliegue pertenece al paso 3, no a este cambio.

## Non-goals

- Implementar durante esta propuesta; requiere revisión y un nuevo inicio explícito de apply.
- Compose, Spectral, oasdiff, cambios de dependencias o configuración protegida y altas en `scripts/protected-tests.txt`.
- Dominio, DTOs de negocio compartidos, reescritura de contratos, permisos o comprobación de versión de sesión en el gateway.
- Rate limiting distribuido, reintentos automáticos, circuit breakers o exposición pública de contratos internos/JWKS.
