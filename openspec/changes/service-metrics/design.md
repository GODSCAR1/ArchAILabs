# Design

## Context

Ver `proposal.md` para motivación y alcance. Referencia funcional: `docs/lab-s26-enunciado.md`, incluidos sus apartados de adaptación y semántica, más las aclaraciones humanas de esta sesión.

Evidencias del repositorio durante la exploración inicial:

- Los cuatro proyectos ya incluyen Actuator. La raíz expone `health,metrics`; los otros, `health`. La raíz se llama `master-acdc`; los otros nombres coinciden con el objetivo.
- `ActuatorSecurityIT` y `api-security` esperan Basic para metrics; `gateway-edge` espera health público en el puerto principal. Los deltas sustituyen explícitamente esos contratos. Los nombres históricos de los escenarios se conservan para mantener su trazabilidad, aunque ahora verifican la retirada de metrics.
- `HandleCheckoutReplyService` y `HandleCheckoutTimeoutService` comparan snapshots y evitan efectos de respuestas ignoradas. `CheckoutConfiguration` conecta los servicios con decoradores transaccionales.
- V19 ya contiene `checkout_saga.created_at`; `CheckoutSagaStoreAdapter` no lo selecciona y `StoredCheckoutSaga` solo devuelve agregado y versión. No hace falta una tabla ni una migración nueva para medir desde la creación persistida.
- Hay cinco relays activos en la raíz: `OutboxKafkaRelay`, `CheckoutCommandKafkaRelay`, `BillingCheckoutKafkaRelay`, `InventoryCheckoutKafkaRelay` e `InventoryStockKafkaRelay`.
- Los factories Kafka se construyen manualmente (por ejemplo, `CheckoutConfiguration.consumerFactory`); no se puede asumir que reciben automáticamente los listeners de métricas de los factories autoconfigurados.
- La base `IntegrationTest` de raíz ya arranca en `RANDOM_PORT`, comparte contenedores y configuración. Las subclases no pueden añadir perfiles, propiedades, imports o mocks.
- En gateway `gateway-route` es una configuración; sus instancias son `ordering`, `catalog` y `payments`. La persona confirmó mantener estos nombres reales.

La preparación de la zona protegida ya está en la rama y es de la persona: los cuatro POM, sus `application*`, el matcher `prometheusOnManagementPort` en las cuatro configuraciones de seguridad y `@AutoConfigureMetrics`/`@AutoConfigureTracing` en las cuatro bases de integración. Este diseño no rediseña esa preparación: la documenta y define lo que el change implementa encima.

## Goals / Non-Goals

**Goals:** medir el flujo existente sin modificar decisiones del agregado, exportar series reales y demostrar la separación de puertos mediante HTTP real.

**Non-Goals:** persistir contadores, reconstruir métricas históricas, añadir estados/eventos/contratos públicos o introducir infraestructura de observabilidad. No se alteran umbrales ni estrategias de resiliencia.

## Decisions

### 1. Registro y exposición de gestión

La preparación humana ya incorporó en los cuatro `pom.xml` el registro Prometheus, `spring-boot-starter-opentelemetry`, `opentelemetry-logback-appender-1.0` y los starters de test (`actuator-test`, `opentelemetry-test`). En los `application*` quedaron `health,prometheus`, `management.metrics.tags.application` con el nombre del servicio, histogramas HTTP de servidor y cliente, muestreo 1.0 y `observation-enabled` de Kafka. La raíz se identifica como `ordering-service` con `management.metrics.tags.application=ordering-service` (y `management.opentelemetry.resource-attributes.service.name=ordering-service`); no se renombra `spring.application.name`.

El aislamiento de gestión no usa una cadena de seguridad aparte: en las cuatro configuraciones existentes se añadió el matcher `prometheusOnManagementPort`, que permite `GET /actuator/prometheus` anónimo solo si `local.management.port` coincide con el puerto de la petición. Los endpoints no expuestos (`metrics`, `env`, `configprops`) simplemente no se exponen: no se fabrica un 404 ProblemDetail para endpoints retirados. Mantener JWT y CSRF de la API conforme a ADR 0011.

Alternativa descartada: mantener Actuator en el puerto principal protegido por Basic; contradice el alcance y permite acceso a la superficie operativa por el borde.

### 2. Puerto de observación y semántica de negocio

Crear `ordering.application.port.OrderMetrics`, sin dependencias de frameworks, y `PaymentMethod` en `ordering.application` con un único valor que exporta `card`. Esta ubicación del puerto sigue la petición explícita; no se mueve ningún puerto existente. Usar tipos cerrados, `Duration` y el motivo de fallo ya existente, filtrado a los cuatro motivos admitidos. No aceptar `String` libre para etiquetas.

Implementar el adaptador Micrometer en `ordering.infrastructure.adapters.out.observability`, junto a los adaptadores de observabilidad actuales. Registrar una sola vez los meters y mantener sus referencias; configurar `publishPercentileHistogram()` en el timer. La tabla que se añadirá a `AGENTS.md`:

| Nombre | Tipo | Etiquetas propias | Disparador/fuente |
|---|---|---|---|
| `shop.orders.paid` | Counter | `method=card` | Captura válida aplicada y confirmada, antes de la factura |
| `shop.payments.rejected` | Counter | `method=card`, `reason` | Primera entrada confirmada en FAILED por un motivo de pago |
| `shop.checkout.duration` | Timer con histograma | `method=card` | Primera entrada confirmada en COMPLETED o FAILED |
| `shop.outbox.pending` | Gauge | Ninguna | Suma actual de pendientes locales en cada scrape |

`reason`: exactamente `PAYMENT_DECLINED`, `PAYMENT_TIMEOUT`, `PAYMENT_GATEWAY_UNAVAILABLE`, `PAYMENT_CAPACITY_EXCEEDED`. `application` es común a los cuatro meters. El gauge no añade `module`, `table` ni `outbox`.

Conectar la observación donde los servicios conocen el snapshot anterior y posterior. Una captura tardía ignorada no cuenta; un timeout de pago solo produce rechazo cuando termina la compensación en FAILED. El camino de timeout debe cubrir también finales por inventario para la duración. `COMPENSATION_STUCK` no es terminal. Reintentar una compensación no reinicia el tiempo de creación.

Ampliar la información cargada de `StoredCheckoutSaga` con `createdAt` desde la columna existente, a través del mapper de persistencia, sin tocar el snapshot ni los contratos de eventos. Calcular `Duration.between(createdAt, now)` con el `Clock` inyectado y el instante de la transición. Actualizar todos los constructores/fakes afectados, sin sobrecargas de compatibilidad. Si una firma protegida resulta afectada, detenerse para decisión humana.

El adaptador de métricas difiere los incrementos y muestras hasta `afterCommit` mediante sincronización transaccional de infraestructura. El servicio describe la observación; no conoce Spring ni transacciones. Fuera de transacción, el adaptador puede registrar directamente para su test unitario. Un rollback no registra nada. No añadir eventos de dominio exclusivamente para métricas ni llamadas remotas.

Alternativas descartadas: instrumentar el listener antes del caso de uso (contaría duplicados), contar al enviar el comando de cobro (no confirma el cobro) y usar Timer.Sample en memoria (pierde el inicio al reiniciar).

### 3. Gauge agregado con consultas propiedad de cada contexto

Decisión aprobada por la persona: cada contexto consulta solo sus tablas; una composición técnica suma los resultados. No crear un puerto de negocio entre contextos ni permitir que el adaptador de ordering consulte tablas de inventory/billing.

| Dueño del adaptador de consulta | Tabla | Predicado de pendiente |
|---|---|---|
| ordering | `outbox_event` | `message IS NOT NULL AND published_at IS NULL` |
| ordering | `checkout_command_outbox` | `published_at IS NULL` |
| billing | `billing_checkout_outbox` | `published_at IS NULL` |
| inventory | `inventory_checkout_outbox` | `published_at IS NULL` |
| inventory | `inventory_stock_outbox` | `published_at IS NULL` |

Cada configuración local expone una contribución técnica de conteo (`LongSupplier` con identificación de bean específica); un ensamblado técnico de observabilidad del proceso raíz registra un único gauge que suma esas contribuciones. El adaptador Micrometer de ordering recibe la fuente agregada, no repositorios ni tipos de adaptadores ajenos. Conservar referencias fuertes a la fuente del gauge. No registrar cinco gauges con el mismo id: el registro descartaría contribuciones duplicadas.

Usar COUNT agregado con los predicados anteriores; una consulta por contexto (máximo tres por scrape), sin cargar filas ni locks de relay. Basta el COUNT con su predicado: no se mide con EXPLAIN ni se añaden índices. No contar `order_confirmation_outbox` ni `payments.checkout_reply_outbox`, perteneciente a otro proceso. El total incluye pendientes bloqueados temporalmente por versiones anteriores, no solo las filas elegibles para el siguiente batch.

Alternativas descartadas: SQL de ordering sobre tablas ajenas (ADR 0013/0014) y etiquetas por outbox (contradice el contrato). Si las reglas existentes interpretan la composición técnica aprobada como un nuevo cruce, no sortearlas: revisión humana del ensamblado y del mapa antes de implementar ese cruce.

### 4. Binders técnicos y contrato de exportación

Comprobar el árbol de dependencias y autoconfiguración antes de añadir binders manuales: evitar dobles registros. Si falta `resilience4j-micrometer`, su inclusión necesita la misma autorización humana que los POM. No fabricar series técnicas en tests.

| Proyecto | Series/instancias esperadas tras estímulo real |
|---|---|
| raíz | HTTP servidor/cliente, circuito `catalog`, pool HikariCP y lag de consumidores de proyecciones/checkout/inventory/billing |
| catalog-service | HTTP servidor/cliente cuando llama HTTP, lag de consumidores de catálogo |
| payments-service | HTTP servidor/cliente, circuito y retry `paymentGateway`, pool HikariCP, lag del consumidor de checkout |
| gateway | HTTP servidor/cliente del proxy, circuitos `ordering`, `catalog`, `payments`; no inventar retry, pool o consumidor |

El bulkhead `checkout` conserva su nombre; no se añade un circuito con ese nombre. En las fábricas de Kafka manuales se añade únicamente el listener de métricas de Micrometer, sin reordenar nada: otro change toca esos mismos ficheros en paralelo. La observación/tracing de Kafka no sustituye las métricas nativas del cliente ni es parte de este change.

Series estables a comprobar: `http_server_requests_seconds_{bucket,count,sum}`, equivalentes de cliente, `resilience4j_circuitbreaker_state`, `hikaricp_connections_{active,max}` y las series de negocio del delta. Para retry y lag, confirmar en el scrape real el nombre exportado por las versiones instaladas (posibles `resilience4j_retry_calls_total` y `kafka_consumer_fetch_manager_records_lag_max`) y fijarlo literalmente en el test/documentación de entrega; no aceptar aserciones vagas sobre un prefijo. Para el lag basta con que la serie exacta aparezca asociada al cliente del grupo tras consumir; no se mide un valor numérico de lag.

Si el transporte HTTP del gateway u otro cliente no genera `http.client.requests` automáticamente, instrumentar su transporte/builder existente con el registro de observaciones; probar el tráfico de producción con WireMock, sin cambiar timeouts/reintentos. No sustituir clientes como parte de este change.

### 5. Tests compartidos y matriz de comprobación

- Unitario `MicrometerOrderMetricsAdapterTest` con `SimpleMeterRegistry`: nombres, tipos, conjuntos exactos de etiquetas, incrementos, cuenta/suma de timer, configuración de histograma y gauge que cambia al cambiar la fuente. El registro simple no demuestra los nombres Prometheus ni los buckets exportados.
- Tests de aplicación para captura válida, duplicada/tardía, motivos de FAILED, inventario, estados intermedios, timeout y duración desde creación recargada.
- IT de persistencia y transacciones para conservar `created_at`, reintentos CAS, rollback y ausencia de incrementos duplicados; fakes de puertos solo en unitarios, base real en IT.
- `ServiceMetricsContractIT` en cada proyecto: `@AutoConfigureMetrics`/`@AutoConfigureTracing` ya están en la base común; el puerto de gestión aleatorio se fija con `management.server.port=0` en las propiedades comunes de test de cada servicio (no en las subclases). Acceso HTTP real con los puertos inyectados. No añadir configuración a la subclase ni otro contexto.
- Producir tráfico antes del scrape: rutas de negocio, HTTP saliente a WireMock, llamadas a circuitos/retry, conexión real al pool, mensajes Kafka con asignación y polling. Esperar condiciones acotadas sin `Thread.sleep`.
- Afirmar muestras numéricas, etiquetas, buckets y tipos, no solo líneas HELP. Para contadores compartidos comparar deltas; no limpiar globalmente el registro y borrar binders del contexto.
- `GatewayProxyIT`: peticiones autenticadas a `/actuator/**` devuelven 404 y WireMock registra cero llamadas a todos los destinos. El 200 de gestión del gateway debe contener `application=gateway`, no métricas del backend.
- El agente adapta `ActuatorSecurityIT` al nuevo contrato. Si falla una fila de `SecurityMatrixIT` u otro test protegido, apunta el código real que devuelve y se detiene: lo ajusta la persona. Conserva las pruebas de API, roles, objeto ajeno, CSRF y tokens reales.

Cada escenario del delta tendrá `@DisplayName` con su título exacto; los métodos siguen `should_<comportamiento>_when_<condición>`.

## Reglas de arquitectura

- `domain` y `application` no dependen de Micrometer, Spring, Kafka ni OpenTelemetry; `OrderMetrics` es Java puro.
- Aplicación depende del puerto y dominio propios; infraestructura implementa el puerto; config ensambla, sin decidir transiciones.
- Ordering, billing e inventory conservan propiedad exclusiva de persistencia. La composición técnica no introduce dependencia de negocio entre esos módulos (ADR 0013 y ADR 0014).
- No se llama de un adaptador a otro; las contribuciones se conectan en configuración mediante el contrato técnico JDK aprobado.
- Gateway no importa módulos de negocio. Los consumidores Kafka mantienen grupos, ACK, DLT y contratos actuales.
- Ejecutar las reglas existentes de capas, ciclos, puertos y propiedad de tablas. Las reglas ArchUnit nuevas son tarea humana externa al change; no se modifican para aceptar el diseño.

## Risks / Trade-offs

- [Fallo de proceso después del commit y antes de registrar] → La telemetría en memoria puede perder esa observación y se reinicia por proceso; no es contabilidad. La SAGA y los mensajes conservan su durabilidad; no se añade otro outbox para métricas.
- [Contar antes del commit o contar mensajes repetidos] → Sincronización afterCommit, comparación de transiciones y tests de rollback/reentrega.
- [Scrape costoso o base caída] → Conteos agregados sobre pendientes e IT con histórico; un fallo no se representa como cero pendientes. El gauge puede resultar no disponible/no finito y se documenta al operador, sin alterar negocio.
- [La etiqueta `application` no coincide con `spring.application.name` en la raíz] → La identidad métrica es `management.metrics.tags.application=ordering-service`; el panel debe usar esa etiqueta y no `spring.application.name`. Documentado en la tabla de AGENTS.md.
- [Healthchecks aún apuntan al puerto principal] → Despliegue coordinado con el cambio humano de compose; no publicar 8081 al host.
- [Puertos fijos o anotaciones diferentes multiplican contextos] → Configuración común y puertos aleatorios de test aprobados por persona.

## Migration Plan

1. Revisar los artefactos y las sustituciones de contratos de seguridad. No implementar hasta una nueva solicitud de apply.
2. La preparación de POM, `application*`, seguridad y bases de integración ya está en la rama (persona). Este change implementa la instrumentación restante y los tests.
3. Implementar registro, instrumentación y tests. Reutilizar `created_at`; no editar migraciones publicadas. Si se necesita un índice nuevo, migración aditiva y su IT.
4. Ejecutar unitarios, contrato de métricas en los cuatro proyectos, todos los IT de ordering e identity y los IT de billing/inventory afectados. Usar homelab según las reglas del repositorio; no lanzar suites en paralelo.
5. Ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo 600 s; no editar el script. Actualizar el grafo tras cambios de código.
6. La persona coordina el despliegue con healthchecks a 8081 y scrape interno. Rollback: revertir conjuntamente versión/configuración y healthchecks; no hay datos nuevos que eliminar.
