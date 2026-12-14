# Tasks

Todos los artefactos revisados tras la revisión de la persona (2026-12-12). Los nombres nuevos de tests son propuestos. Cada escenario se vincula con `@DisplayName("<título exacto de la spec>")`; los métodos usan `should_<comportamiento>_when_<condición>`. Los tests de integración se ejecutan secuencialmente con `scripts/remote-run.sh`, desde el proyecto correspondiente; nunca suites paralelas sobre los contenedores compartidos.

## 1. Base aportada por la persona y appender Logback

La preparación protegida llega fusionada desde lab/s26: dependencias (`spring-boot-starter-opentelemetry`, `opentelemetry-logback-appender-1.0` `2.34.0-alpha`, starters de test), `management.tracing.sampling.probability=1.0`, `spring.kafka.template/listener.observation-enabled=true`, `service.name=ordering-service` en la raíz (sin renombrar `spring.application.name`) y `@AutoConfigureTracing` en las cuatro bases `IntegrationTest`. Los endpoints OTLP los aporta solo el compose por variable de entorno; sin ellos no se exporta nada.

- [x] 1.1 Cablear el appender OpenTelemetry de Logback en las cuatro aplicaciones contra el SDK gestionado por Boot, sin tocar POM ni bases. Verificación: arranque de cada servicio con las dependencias ya presentes; la exportación real a Loki la comprueba la persona en el paso 6/9 del lab, no un test de esta entrega.

## 2. Contexto persistente en todos los outboxes

- [x] 2.1 Añadir `src/main/resources/db/migration/V23__outbox_trace_context.sql` (cinco tablas de raíz) y `payments-service/src/main/resources/db/migration/V4__outbox_trace_context.sql` (`payments.checkout_reply_outbox`), con `traceparent` nullable. Si `SchemaIT` u otro guardián espera otra versión de Flyway, apuntar el valor esperado y detenerse: lo cambia la persona. Crear `OutboxTraceMigrationIT` en ambos proyectos para «Mensajes anteriores siguen publicándose» (migrar V22/V3 con filas anteriores, conservar datos y permitir escrituras antiguas).
- [x] 2.2 Capturar contexto en `OrderEventsAdapter`, `CheckoutEventsOutboxAdapter` y `CheckoutCommandOutboxAdapter` sin cambiar sus payloads ni puertos de dominio. Verificar «Contexto y mensaje se confirman juntos» en `OrderingOutboxTraceIT`, cubriendo evento, progreso y comando, con y sin span y rollback; ejecutar `OrderEventOutboxAtomicityIT` y `CheckoutCommandOutboxIT`.
- [x] 2.3 Capturar contexto en todos los INSERT de `StockRepositoryAdapter` (ambos caminos), `StockOutboxProjectionAdapter` y `CheckoutReplyOutboxAdapter`. Verificar el mismo escenario en `InventoryOutboxTraceIT`, con cambio de saldo, reconciliación y respuesta; ejecutar `InventoryStockOutboxIT`.
- [x] 2.4 Capturar contexto en `BillingReplyOutboxAdapter` y `payments-service/.../PaymentEventsAdapter`. Verificar el mismo escenario en `BillingOutboxTraceIT` y `PaymentOutboxTraceIT`, incluyendo ausencia de contexto y rollback; conservar las pruebas de idempotencia de ambos participantes. Actualizar `docs/events.md` con la tabla de outboxes y el metadato de transporte, sin editar contratos de `api/events/`.

## 3. Observación y continuidad Kafka

- [x] 3.1 Conectar el registro de observaciones real en los templates y fábricas manuales inventariados en design.md (la observación ya está activada por la persona); verificar con `KafkaTracingConfigurationTest` en raíz, Catálogo y Pagos los objetos usados. Ejecutar los tests existentes de políticas de fallo, sin cambiar reintentos, grupos, ACK o DLT. Para archivos protegidos, aplicar únicamente la intervención autorizada.
- [x] 3.2 Leer y restaurar traceparent por registro en los seis relays; aislar contextos NULL/inválidos y cerrar scope en éxito y fallo. Casos completos (NULL, inválido, lote mixto, reenvío, padre distinto) solo en `OutboxKafkaRelay`; en los otros cinco relays, un test cada uno que demuestre que el traceparent guardado llega como padre al consumidor. Verificar «Relay ajeno no sustituye la traza de origen», «Reenvío conserva correlación e identidad», «Lote de trazas distintas no mezcla contextos» y «Mensajes anteriores siguen publicándose». Afirmar cabecera válida, traceId del span consumidor y conservación de eventId; ejecutar las pruebas existentes de orden, progreso y publicación.
- [x] 3.3 Verificar que consumidores reales de Inventario, Pedidos, Facturación, Pagos y Catálogo reciben el contexto antes de invocar sus casos de uso y que las respuestas durables lo conservan, mediante `CheckoutKafkaTraceIT`, `PaymentKafkaTraceIT` y `CatalogKafkaTraceIT`; documentar en `docs/events.md` el padre recuperado y las raíces nuevas de operaciones sin contexto.

## 4. HTTP y atributos del pago

- [x] 4.1 Verificar propagación HTTP en `HttpTracePropagationIT` (raíz) y `GatewayTracePropagationIT` con WireMock y `@AutoConfigureTracing` (ya en las bases): «Creación propaga el identificador por HTTP» y «Contexto ausente o inválido inicia una traza válida». Afirmar el traceId exacto entre la petición y el traceparent recibido por WireMock, y mantener 202/Location/ETag; ejecutar `GatewayProxyIT` y `CatalogOrderAmountCalculatorIT`.
- [x] 4.2 Abrir el span de pago en la entrada de infraestructura de Pagos con `order.id` del comando y `payment.method=card` como constante del adaptador, citando la decisión «Semántica de las métricas de negocio». Verificar «Captura correlaciona pedido con método card» en `PaymentTracePropagationIT` con Kafka y WireMock, además de `PaymentGatewayResilienceIT`; comprobar que no se exportan datos sensibles ni se cambian importes o semántica de timeout.

## 5. Correlación de errores

- [x] 5.1 Enriquecer ProblemDetail en todos los emisores listados en design.md (MVC, framework, seguridad y respuestas funcionales/locales del gateway), conservando types existentes y usando `about:blank` en el 500 genérico. Tests nuevos solo dos: `ProblemDetailTraceIT` con 500 provocado («Error interno provocado devuelve su traza») y un 401 por HTTP real («Rechazos de seguridad tienen traza»). No añadir matriz de regresión 401/403/404/429/503/504.
- [x] 5.2 Verificar que los errores locales del gateway y los problemas remotos reenviados conservan el traceId a través de los IT existentes (`GatewayProxyIT`, `GatewayCircuitBreakerIT`) con WireMock, sin tests nuevos dedicados; actualizar la documentación de errores con la extensión traceId. Si cambia el contrato generado, regenerar y comprobar OpenAPI, nunca editarlo a mano.

## 6. Integración y cierre del apply

- [x] 6.1 Crear `CheckoutDistributedTraceIT` reutilizando soporte común y participante real de Pagos. Verificar «Compra completa conserva una sola traza» sin depender de Jaeger/Loki: HTTP 202 y un único traceId a través de gateway → ordering → catalog → reserva y respuestas → payments → WireMock de pasarela → respuesta → PAID → factura; comprobar también estado, stock y factura. No sustituir el consumidor ni el productor por mocks.
- [x] 6.2 Ejecutar todos los IT de ordering e identity, más los IT afectados de inventory, billing, catalog-service, payments-service y gateway, secuencialmente con `scripts/remote-run.sh`. Verificación: informes Failsafe de cada proyecto, incluidos los tests nuevos y las regresiones enumeradas. Si el homelab falla, detenerse sin ejecutar en local ni desactivar tests.
- [x] 6.3 Ejecutar formato, `graphify update .` tras cambios de código y `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s; verificar también `openspec validate distributed-tracing --strict`. Registrar resultados reales y bloqueos, comprobar que los tests ArchUnit existentes siguen en verde y que no se editaron los archivos excluidos. No archivar ni sincronizar specs.

## Workflow follow-up

- La persona mantiene compose, backends de observabilidad, runbooks, nuevas reglas ArchUnit y la incorporación de tests al verify del laboratorio.
- Las relaciones OTLP en `docs/architecture/workspace.dsl` están fuera del alcance.
- La comprobación visual en Jaeger/Loki y el incidente del laboratorio son trabajo posterior de la persona, no evidencia sustituida por los tests locales.
- La persona revisa cada diff protegido, cierra la ventana y ejecuta el pipeline completo antes del PR; solo ella sincroniza o archiva la propuesta tras revisar.
