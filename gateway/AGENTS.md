# Gateway

Frontera técnica sin dominio ni dependencias de los módulos de negocio. Valida la identidad en el borde;
los servicios conservan las decisiones de autorización, revocación y negocio.

No modifiques código fuera de este directorio.

| Ruta | Destino |
|---|---|
| `/api/orders/**`, `/api/auth/**` | ordering-service |
| `/api/products/*/reservations` | ordering-service |
| `/api/products/**` | catalog-service |
| `/api/payments/**` | payments-service |
| `/api/admin/**`, `/api/users/**` | ordering-service |
| `/actuator/health`, `/actuator/prometheus` (puerto de gestión) | gateway (local; nunca se reenvía) |

Las reservas preceden a productos. `/internal/**`, `/.well-known/**` y `/actuator/**` no se publican:
health y prometheus viven solo en el puerto de gestión (8081 en Compose, no publicado) y el proxy
responde 404 a `/actuator/**` en el puerto principal. Los healthchecks externos deben apuntar a ese
puerto de gestión.

El gateway elimina sin distinguir mayúsculas `X-Customer-Id`, `X-User-Id`, `X-User`, `X-Username`,
`X-Authenticated-User`, `X-Principal`, `X-Role`, `X-Roles`, `X-Authorities`, `X-Permissions`,
`X-Forwarded-User`, `X-Forwarded-Email`, `X-Forwarded-Roles` y la familia `X-Auth-Request-*`:
son identidad o permisos no fiables aportados desde fuera. Conserva `Authorization`, `Cookie` y
`X-XSRF-TOKEN`.

Pipeline local: `bash ./mvnw -f gateway/pom.xml -B verify` desde la raíz. El Verify de raíz
comprueba el umbral vinculante. La documentación y las evidencias de una tarea iniciada desde la raíz
se rigen por el AGENTS raíz.
