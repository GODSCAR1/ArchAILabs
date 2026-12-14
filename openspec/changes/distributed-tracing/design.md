# Design

## Context

Motivación y alcance: `proposal.md`. Referencia normativa del laboratorio: paso 6, tests HTTP/Kafka/errores del paso 7 y «Adaptación a este repo» en `docs/lab-s26-enunciado.md`.

El proyecto raíz usa Spring Boot 4.1.1 y se anuncia como `master-acdc`; los otros tres servicios ya tienen los nombres acordados. Las dependencias y la configuración base de trazado llegan preparadas en lab/s26 (ver decisión 1). La consulta inicial a graphify no pudo ejecutarse porque falta el grafo; el inventario siguiente está confirmado en fuentes.

El checkout aceptado con 202 pasa por reserva, cobro y facturación. Sus mensajes se publican más tarde desde seis outboxes activos. `OutboxKafkaRelay` y los demás relays construyen sus propios `KafkaTemplate`, por lo que una propiedad de autoconfiguración por sí sola no alcanza. También hay templates propios para DLT y fábricas de consumidores explícitas.

`PaymentCheckoutListener` recibe orderId, sagaId, total y moneda; no recibe método de pago. `PaymentGatewayAdapter` recibe sagaId, total y moneda. Los errores salen tanto por MVC como por serialización directa en filtros de seguridad y respuestas funcionales del gateway. Un advice MVC por sí solo no cubre todos los casos.

Las specs consultadas (`gateway-edge`, `checkout-messaging-contracts`, `order-event-publication`) exigen transparencia del proxy, payloads mínimos y entrega durable. La extensión transversal no cambia esas obligaciones. Algunos escenarios históricos de publicación describen confirmación HTTP; no se reutilizan como flujo de aceptación: manda el checkout asíncrono del ADR 0021 y la adaptación S26.

## Goals / Non-Goals

**Goals:**
- Recuperar el padre correcto a través del almacenamiento durable, sin atribuir el mensaje a la ejecución periódica del relay.
- Instrumentar en infraestructura, con los componentes autoconfigurados y pruebas de propagación real.
- Mantener continuidad tanto en comandos como en respuestas y eventos derivados.

**Non-Goals:**
- Introducir un framework transversal propio, un nuevo módulo compartido o datos de tracing en dominio/aplicación.
- Guardar payloads, bearer, cookies o baggage arbitrario en telemetría.
- Prometer continuidad con una petición histórica para operaciones autónomas sin contexto, como un nuevo comando generado por un timeout; esas operaciones inician una traza nueva. Los reenvíos del mismo mensaje sí conservan su contexto durable.

## Decisions

### 1. SDK, appender y configuración base aportados por la persona

Las dependencias (`spring-boot-starter-opentelemetry`, `opentelemetry-logback-appender-1.0` `2.34.0-alpha`, starters de test), el muestreo `management.tracing.sampling.probability=1.0`, la observación Kafka (`spring.kafka.template.observation-enabled` y `spring.kafka.listener.observation-enabled` en `true`), el `service.name=ordering-service` de la raíz y `@AutoConfigureTracing` en las cuatro bases `IntegrationTest` llegan ya preparados en lab/s26. No se renombra `spring.application.name`: la identidad de telemetría la fija `service.name`, no el nombre de aplicación.

Los endpoints de exportación no van en las propiedades, ni con localhost por defecto. El compose define `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` y `MANAGEMENT_OPENTELEMETRY_LOGGING_EXPORT_OTLP_ENDPOINT`; sin esas variables no se exporta nada, ni en local ni en los tests. El atributo de recurso `service.name` usa el nombre acordado y Loki lo normaliza a `service_name`; los identificadores del log se transportan como contexto OTLP, no concatenando cuerpos o tokens.

El appender OpenTelemetry de Logback se conecta al SDK gestionado por Boot en la configuración Logback de cada aplicación: la dependencia ya está, falta solo el XML que lo declara.

Alternativa descartada: agente Java adicional o SDK global construido manualmente, que duplicaría instrumentación. El puerto de gestión 8081 y las métricas pertenecen a otros cambios.

### 2. Migraciones aditivas y captura en el escritor propietario

Añadir `traceparent` nullable, como metadato técnico, sin valor por defecto que invente contexto y sin backfill. V23 de la raíz modifica las cinco tablas locales; V4 de payments modifica su outbox. Si `SchemaIT` u otro guardián espera otra versión de Flyway, apuntar el valor esperado y detenerse: lo cambia la persona, nunca sobrescribir una migración publicada.

| Outbox activo | Escritores que deben capturar contexto | Relay |
|---|---|---|
| `outbox_event` | `OrderEventsAdapter`, `CheckoutEventsOutboxAdapter` | `OutboxKafkaRelay` |
| `checkout_command_outbox` | `CheckoutCommandOutboxAdapter` | `CheckoutCommandKafkaRelay` |
| `inventory_stock_outbox` | `StockRepositoryAdapter` (ambos caminos), `StockOutboxProjectionAdapter` | `InventoryStockKafkaRelay` |
| `inventory_checkout_outbox` | `CheckoutReplyOutboxAdapter` | `InventoryCheckoutKafkaRelay` |
| `billing_checkout_outbox` | `BillingReplyOutboxAdapter` | `BillingCheckoutKafkaRelay` |
| `payments.checkout_reply_outbox` | `PaymentEventsAdapter` | `PaymentRepliesKafkaRelay` |

Las clases están bajo `<módulo>/infrastructure/adapters/out/{events,persistence,messaging}`; Pagos está en `payments-service/src/main/java`. El antiguo `order_confirmation_outbox` fue eliminado por V17: no se recrea. Catálogo y gateway no tienen outbox ni necesitan Flyway para esto.

Capturar mediante el propagador W3C del trazador actual dentro del INSERT existente, en la misma transacción. Sin span válido se escribe NULL. No cambiar records de dominio ni comandos de aplicación para transportar una preocupación técnica. Se conservan eventId, mensajes, fechas, restricciones, pendientes y publicados.

Alternativa descartada: guardar solo traceId, que pierde el span padre y los flags; o insertar traceparent en JSON de negocio, que altera innecesariamente los contratos protegidos.

### 3. Recuperación de contexto y observación Kafka

En cada relay leer `traceparent` junto al mensaje y abrir un scope aislado por registro, con el contexto extraído como padre del span productor. El `KafkaTemplate` debe usar el `ObservationRegistry` real y tener observación activada. La cabecera efectiva la inyecta esa observación desde el padre recuperado; debe haber un único traceparent efectivo, con el traceId guardado y un spanId de producción. No es necesario que los 55 caracteres sean idénticos al padre persistido.

Cerrar/restaurar el scope incluso cuando falla el envío. Para NULL o contexto inválido crear una raíz nueva, no heredar el scope del planificador ni el del registro anterior. La observación Kafka no debe sobrescribir con la traza del relay una cabecera copiada manualmente: restaurar primero el padre evita esa carrera conceptual.

Conservar la transacción, `FOR UPDATE SKIP LOCKED`, exclusión de mensajes anteriores pendientes, ACK antes del marcado y la restauración del flag de interrupción. Reenvío del mismo registro: mismo traceId/eventId, nuevos spans de intento.

Cobertura de configuración:
- Fábrica por defecto de proyecciones de Pedidos y fábricas explícitas en `CheckoutConfiguration`, `InventoryCheckoutConfiguration`, `BillingCheckoutConfiguration`, `PaymentCheckoutKafkaConfiguration` y `StockLevelEventsConsumerConfiguration`.
- Templates de los seis relays y de `OrderEventsDeadLetters`, `InventoryCheckoutDeadLetters`, `BillingCheckoutDeadLetters`, `PaymentCheckoutDeadLetters` y el template de DLT de `catalog-service/.../OrderEventsConsumerConfiguration`.
- Declaración de productores en `OrderEventsKafkaConfiguration` e `InventoryStockKafkaConfiguration`; verificar los objetos realmente usados, no solo propiedades.

No cambiar política de DLT, reintentos, grupos, claves o concurrencia. La extracción del consumidor debe poner el contexto en scope antes de invocar al caso de uso: así los outboxes de respuestas capturan el mismo traceId.

Alternativa descartada: activar solo `spring.kafka.*.observation-enabled`, porque no configura los objetos construidos manualmente.

### 4. HTTP y span de pago

Mantener clientes de grupos HTTP autoconfigurados: `OrderingConfiguration` configura el grupo de Catálogo y `PaymentCheckoutConfiguration` el de pasarela. Verificar propagación en la frontera con WireMock y en el proxy MVC del gateway, incluido cualquier salto de hilo del circuit breaker. Cuando exista ese salto, usar la propagación de contexto soportada por la infraestructura existente, no mantener scopes globales.

El span explícito de captura se abre en la entrada de infraestructura de Pagos, alrededor de la invocación de captura de `PaymentCheckoutListener`, donde orderId está disponible. Sus atributos son `order.id=command.orderId()` y `payment.method=card`. El método sale de una constante del adaptador de Pagos, citando la decisión «Semántica de las métricas de negocio» del enunciado: hoy la tienda solo cobra con tarjeta. Los spans HTTP de los intentos quedan dentro del pago; no se modifican las reglas de `PaymentGatewayAdapter` ni el orden retry/circuit breaker/bulkhead del ADR 0023.

Se conserva la división transaccional vigente de captura. La inspección muestra una llamada directa del listener al caso de uso; cualquier deuda previa respecto a aislamiento de llamadas del hilo Kafka no se corrige mediante una refactorización de resiliencia dentro de este cambio de trazado.

Alternativa descartada: ampliar CapturePayment con método solo para una etiqueta, o consultar otra persistencia para obtener atributos.

### 5. Cobertura completa de ProblemDetail

Para respuestas MVC, enriquecer ProblemDetail en la frontera web de cada aplicación y cubrir también los errores gestionados por el framework. Para los emisores que serializan directamente, añadir la extensión al construir el problema, antes de escribirlo. No interceptar ni parsear cuerpos arbitrarios del proxy.

Inventario mínimo de caminos:
- Raíz: `OrderExceptionHandler`, `CheckoutSupportExceptionHandler`, `StockReservationExceptionHandler`, `IdentityExceptionHandler`, `ExportExceptionHandler` y `SecurityProblems`.
- Catálogo: `ApiExceptionHandler`, `CatalogSecurityProblems`.
- Pagos: `PaymentController`, `PaymentSecurityProblems`.
- Gateway: `GatewayTransportProblems`, `GatewayFallbackHandler`, el rate limiter de `GatewayRoutes` y el entry point de `GatewaySecurity`.
- Errores del framework y dispatch `/error` de los cuatro proyectos: asegurar el span de petición y la representación ProblemDetail; para un 500 genérico usar `about:blank` y detalle saneado, sin modificar types específicos existentes.

Obtener traceId del contexto de servidor activo, no del texto de una cabecera ni de un UUID inventado. Mantenerlo disponible durante el dispatch de error si el scope original ya terminó. Probar por HTTP real el orden de filtros: MockMvc solo no demuestra que la observación englobe los 401/403.

El proxy conserva bytes y cabeceras contractuales del problema remoto, incluido su traceId; no sustituye ese valor por uno local. La adición debe cubrir construcción local, no reescritura global.

Alternativa descartada: un único `ResponseBodyAdvice` como solución completa, porque seguridad y rutas funcionales pueden evitarlo.

### 6. Tests sin capturador en memoria ni cambios en bases

La propagación se demuestra con lo observable en la frontera: el `traceparent` que recibe WireMock, las cabeceras de los registros de Kafka y el `traceId` del ProblemDetail. No se añade capturador de spans en memoria ni cambios en POM o bases para ello; `@AutoConfigureTracing` ya está en las bases por la persona.

Plan de comprobación:
- HTTP real: comparar el traceId entre la petición de entrada y el `traceparent` de salida que recibe WireMock, en el cliente de Catálogo y el gateway. Pagos → WireMock: comparar con el contexto del comando Kafka.
- Relays: en `OutboxKafkaRelay`, los casos completos (NULL, inválido, lote mixto, reenvío y padre distinto). En los otros cinco relays, un test cada uno que demuestre que el traceparent guardado llega como padre al consumidor.
- 500 provocado y 401 por HTTP real: traceId en el ProblemDetail. No se añade matriz de regresión de errores.
- Configuración: SDK instalado, recurso y sin endpoint de exportación en tests (sin variables de entorno no se exporta nada). Un capturador en memoria no equivale a afirmar recepción real en Loki.

Los nombres nuevos de tests de tasks.md son propuestos. Cada escenario usa su título exacto como `@DisplayName`; los métodos siguen `should_<comportamiento>_when_<condición>`.

### Reglas de arquitectura

Conforme a ADR 0012, ADR 0013 y ADR 0014:
- `domain` y `application` no dependen de Micrometer, OpenTelemetry, Kafka ni HTTP. Las reglas existentes de dependencias de esas capas siguen aplicando; las nuevas reglas específicas del lab son tarea de la persona.
- Cada contexto solo modifica su propio escritor/relay y su persistencia; no hay nuevas dependencias entre módulos ni shared kernel de telemetría.
- Los adaptadores de entrada siguen llamando a casos de uso; no consultan puertos de salida para obtener etiquetas.
- El gateway no importa módulos de negocio. La relación ordering → catalog sigue siendo HTTP desde infraestructura; el checkout y las respuestas siguen los canales existentes.
- ArchUnit conserva `layers_only_point_towards_the_domain`, `adapters_do_not_know_each_other`, `modules_are_free_of_cycles`, las reglas de puertos publicados, propiedad de tablas y ubicación de Kafka. No se debilitan para compartir un helper.

Las relaciones OTLP en `docs/architecture/workspace.dsl` quedan fuera del alcance de este change.

## Risks / Trade-offs

- [SDK o appender incompatible] → resolver contra Boot 4.1.1 con la persona y comprobar el appender instalado, sin versiones improvisadas.
- [Muestreo del 100 % aumenta volumen] → elección explícita del laboratorio; no añadir payloads ni identificadores personales. Los flags válidos de un padre remoto se respetan; los tests envían padre muestreado.
- [Contexto del relay contamina el mensaje] → scope por registro y test con padre deliberadamente distinto y lote mixto (caso completo solo en `OutboxKafkaRelay`).
- [Un advice deja seguridad fuera] → tests HTTP reales (500 y 401) y tratamiento explícito de los emisores directos.
- [Método de pago] → constante `card` en el adaptador de Pagos, citando la decisión del enunciado; no se consulta persistencia ajena.
- [Zonas protegidas] → la base ya está fusionada desde lab/s26; solo queda autorizar los emisores protegidos del gateway y configuraciones de consumidores/DLT que haya que ajustar.
- [Docker no disponible en esta sesión] → ejecutar integración en homelab cuando esté configurado; si no responde, detenerse. No sustituir infraestructura por mocks.

## Migration Plan

1. Confirmar que la preparación protegida de lab/s26 está fusionada; autorizar antes del apply los emisores protegidos del gateway y las configuraciones de consumidores/DLT que haya que ajustar.
2. Aplicar V23 raíz y V4 payments con columnas nullable. Si un guardián de versión de Flyway espera otra versión, apuntar el valor y detenerse: lo cambia la persona. Probar migración desde V22/V3 con filas previas pendientes y publicadas, preservando sus datos, y escrituras de la versión anterior.
3. Desplegar lectores/escritores compatibles y cablear el appender Logback; los endpoints OTLP los pone la persona en el compose. Durante el despliegue mixto, mensajes sin contexto siguen funcionando pero pueden iniciar otra traza; no reconstruir padres históricos.
4. Ejecutar tests de propagación y regresión; generar contratos HTTP desde la aplicación si la representación publicada cambia, sin editar OpenAPI a mano.
5. La persona proporciona los endpoints de contenedores y comprueba la traza y los logs reales en Jaeger/Loki. No es requisito de los tests tener esos backends.
6. Rollback: volver al binario anterior y mantener las columnas aditivas. No borrar mensajes, deshacer migraciones publicadas ni bajar gates. La continuidad de trazas se pierde temporalmente; el negocio debe seguir funcionando.
