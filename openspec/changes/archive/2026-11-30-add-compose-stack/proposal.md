# Proposal

## Why

Los cuatro servicios del ADR 0017 ya existen, pero `compose.yaml` solo levanta infraestructura local sin aislamiento de esquemas ni replica set. El paso 3 del lab S23 necesita un despliegue reproducible que pruebe la integración real sin cambiar los contratos de negocio.

## What Changes

- Añadir un Dockerfile con JRE 25 y comprobación HTTP de salud por servicio: raíz (`ordering-service`), `catalog-service`, `payments-service` y `gateway`.
- Sustituir el Compose de infraestructura por el stack completo, con solo el gateway publicado, configuración externa y dependencias saludables en orden.
- Inicializar PostgreSQL con usuarios y esquemas aislados (`ordering`/`public`, `payments`/`payments`); inicializar MongoDB como replica set; separar Redis de sesiones y Redis de caché.
- Exigir secretos externos sin valores de ejemplo ni archivos `.env`; documentar generación y montaje de la clave privada.
- **BREAKING (operativo):** `docker compose up` deja de publicar infraestructura. Añadir `compose.local.yaml`, seleccionado explícitamente, para desarrollo local con puertos de infraestructura ligados a loopback.
- Documentar en la sección Compose de `docs/lab-s23.md` que el benchmark S11 queda pendiente: desde `extract-catalog-service` ejecuta el JAR raíz, que ya no contiene Catálogo, y no es criterio de aceptación del lab S23.
- Registrar en `docs/lab-s23.md`, sección Compose, los resultados reales de salud, flujo por gateway, aislamiento de puertos y permisos; ajustar mínimamente `docs/architecture/workspace.dsl` a los dos Redis.

## Capabilities

### New Capabilities

Ninguna. El cambio configura el despliegue de capacidades existentes.

### Modified Capabilities

Ninguna. `skip_specs: true`: no cambian rutas, respuestas, permisos, reglas de pedidos, persistencia lógica ni política de caché. La lectura pública y health de `product-search` y `api-security` se mantienen; los cambios previos de extracción y gateway ya documentan la separación. Si la implementación necesita modificar un requisito observable de la API, detenerse y revisar esta propuesta antes de implementar.

## Impact

- Altas previstas: cuatro Dockerfiles, `compose.local.yaml`, recursos mínimos de inicialización bajo `docker/` y una comprobación ejecutable del stack fuera de `scripts/`.
- Cambios previstos: `compose.yaml`, `docs/lab-s23.md` y `docs/architecture/workspace.dsl`.
- Sin nuevas dependencias Maven, migraciones, tablas ni puertos entre contextos. No se modifican aplicaciones Java ni archivos protegidos.
- Docker será necesario durante apply para aceptar el despliegue; esta propuesta no afirma haberlo probado.

## Non-goals

- Reparar o ejecutar el benchmark S11; no se toca `bench/` ni `docs/lab-s11.md`.
- Pasos 6, 7 y 9 del lab: caída de Catálogo, fallback de reseñas, contratos y demás trabajos posteriores.
- Cambiar seguridad, CSRF, JWT, TTL, políticas de negocio, guardianes, `application.*`, `pom.xml`, `verify-quality.sh` o `scripts/`.
- Crear o leer `.env`, crear `.env.example`, añadir secretos al repositorio o destruir volúmenes existentes.
- Convertir Compose en despliegue de producción con alta disponibilidad, TLS, orquestador o monitorización adicional.
