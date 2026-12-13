# Proposal

## Why

Hoy la publicación diferida de eventos y comandos corta la correlación entre la petición que crea una compra y su cobro. El paso 6 y los tests de propagación y errores del paso 7 de `docs/lab-s26-enunciado.md`, incluida su adaptación al repositorio, requieren poder seguir esa compra y relacionar sus errores y logs mediante una única traza.

## What Changes

- Instrumentar los cuatro proyectos con propagación W3C, muestreo al 100 % y telemetría identificada como `ordering-service`, `catalog-service`, `payments-service` y `gateway`. Las dependencias y la configuración base llegan preparadas en la rama lab/s26 (tarea de la persona); no se renombra `spring.application.name`, sino que se fija `service.name`.
- Exportar trazas y logs por OTLP; instalar el appender OpenTelemetry de Logback. Los endpoints los aporta solo el compose por variable de entorno; sin esas variables no se exporta nada, ni en local ni en los tests.
- Activar observación en todos los productores y consumidores Kafka reales, incluidos los creados manualmente.
- Conservar `traceparent` al escribir cada outbox activo y recuperar ese contexto al publicar. Añadir V23 en la raíz y V4 en payments-service, sin modificar migraciones publicadas.
- Añadir `traceId` a todos los ProblemDetail propios, también seguridad, errores del framework y errores locales del gateway. El proxy conserva intactos los problemas recibidos de los servicios.
- Añadir `order.id` y `payment.method` al span del pago sin datos personales. `payment.method` es `card`, según la decisión «Semántica de las métricas de negocio» del enunciado (hoy la tienda solo cobra con tarjeta), como constante en el adaptador de Pagos.
- Probar propagación HTTP (traceparent recibido por WireMock), persistencia y propagación Kafka (cabeceras del registro) y correlación de un HTTP 500 provocado (traceId en el ProblemDetail).

## Capabilities

### New Capabilities

- `distributed-tracing`: continuidad y correlación técnica de operaciones HTTP y mensajería durable, errores y logs.

### Modified Capabilities

Ninguna. La capacidad nueva añade correlación transversal; no sustituye los contratos de publicación, checkout o transparencia del gateway.

## Impact

- Raíz: infraestructura de Pedidos, Inventario, Facturación e Identidad; outboxes, relays, clientes HTTP, errores y soporte de tests.
- `payments-service`: captura, cliente de pasarela, respuestas durables, configuración Kafka y errores.
- `catalog-service`: consumidores, HTTP y errores. `gateway`: proxy y errores locales.
- Las dependencias y la configuración base (POM, muestreo, observación Kafka, `service.name`, `@AutoConfigureTracing` en las bases) llegan hechas por la persona en lab/s26. Siguen requiriendo intervención humana los emisores protegidos de errores del gateway y las configuraciones protegidas de consumidores/DLT que haya que ajustar.
- Cambio aditivo de persistencia y de la extensión JSON `traceId`; sin alterar payloads de eventos, claves, grupos, autorización, semántica monetaria ni reintentos.
- La planificación se basa en el código leído directamente: no existe `graphify-out/graph.json` en este checkout.

## Non-goals

- Métricas, histogramas, puerto de gestión, dashboards, alertas, runbooks, carga de caos y evidencias del incidente (otros pasos del laboratorio).
- Editar `compose.yaml`, `observability/`, `docs/runbooks/`, `verify-quality.sh` o nuevas reglas ArchUnit; los mantiene la persona.
- Añadir métodos de pago, cambiar la SAGA o convertir el cobro en una respuesta HTTP síncrona. `POST /api/orders` sigue respondiendo 202.
- Modificar contratos de eventos, zonas protegidas sin autorización, specs principales o archivos archivados.
- Documentar las relaciones OTLP en `docs/architecture/workspace.dsl`.
