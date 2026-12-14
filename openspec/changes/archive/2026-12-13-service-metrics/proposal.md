# Proposal

## Why

Los cuatro servicios carecen de un contrato común de métricas para diagnosticar latencia, errores, cobros y acumulación del outbox. Los pasos 1, 2 y los tests de métricas del paso 7 de `docs/lab-s26-enunciado.md` necesitan series verificables antes de construir el panel.

## What Changes

- Añadir el registro Prometheus en raíz (ordering-service), catalog-service, payments-service y gateway; reutilizar Actuator.
- **BREAKING**: mover Actuator al puerto de gestión 8081, exponer únicamente health y prometheus sin credenciales en ese puerto y retirar metrics de ordering. Sustituye el contrato anterior de operaciones con Basic; el puerto principal no sirve métricas y el gateway no reenvía `/actuator/**`.
- Etiquetar `application` con el nombre del servicio vía `management.metrics.tags.application` (`ordering-service` en la raíz, sin renombrar `spring.application.name`); habilitar histogramas HTTP de servidor y cliente.
- Instrumentar ordering mediante `OrderMetrics` en aplicación y un adaptador de infraestructura: cobros aceptados, rechazos terminales de pago, duración terminal del checkout desde su creación persistida y pendientes de los cinco outboxes activos del proceso.
- Acotar `method` a `card` y `reason` a los cuatro motivos de pago decididos en el enunciado; documentar la tabla en `AGENTS.md`.
- Exponer métricas de circuitos, retries, pool y lag en los servicios donde existen; mantener los nombres reales de los circuitos del gateway (`ordering`, `catalog`, `payments`), según aclaración humana.
- Probar nombres, tipos y etiquetas con registro en memoria y el contrato real de exportación y aislamiento de puertos mediante integración.

## Capabilities

### New Capabilities

- `service-metrics`: contrato de exportación de métricas técnicas y de negocio, histogramas, etiquetas acotadas y semántica de observación del checkout.

### Modified Capabilities

- `api-security`: sustituir operaciones con Basic por exposición limitada al puerto de gestión, preservando autenticación y CSRF de la API.
- `gateway-edge`: separar salud y métricas locales del puerto de negocio y explicitar la exclusión de `/actuator/**` del proxy.

## Impact

- La preparación de la zona protegida ya está en la rama: los cuatro `pom.xml` (registro Prometheus, OTel, logback-appender y starters de test), sus `application*` (health/prometheus, `management.metrics.tags.application`, histogramas, muestreo 1.0 y `observation-enabled` de Kafka), el matcher `prometheusOnManagementPort` en las cuatro configuraciones de seguridad y `@AutoConfigureMetrics`/`@AutoConfigureTracing` en las cuatro bases de integración. Este change implementa la instrumentación restante.
- En ordering: servicios de respuesta/timeout de la SAGA, carga de su instante persistido, ensamblado transaccional y adaptadores de observabilidad. En billing e inventory: conteos locales de sus outboxes. Composición técnica aprobada por la persona; no se introduce acceso de Pedidos a persistencia ajena.
- Los factories de consumidores Kafka creados manualmente requieren comprobar su enlace al registro de métricas.
- El contrato público de `POST /api/orders`, los mensajes Kafka y las transiciones de negocio se conservan. El cambio incompatible es la superficie operativa de Actuator.
- La persona coordina los healthchecks y el acceso interno a 8081 en compose.

## Non-goals

- Infraestructura, dashboards, alertas, trazas, logs OTLP, ejercicios de caos y runbooks.
- Editar `compose.yaml`, `observability/`, `docs/runbooks/`, `verify-quality.sh` o añadir reglas ArchUnit; los mantiene la persona.
- Añadir métodos de pago a la API, alterar compensaciones o resolver hotspots de negocio.
- Usar métricas como registro contable durable o prometer entrega exactamente una vez.
