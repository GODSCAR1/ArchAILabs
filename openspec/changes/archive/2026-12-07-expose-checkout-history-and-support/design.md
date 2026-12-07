# Design

## Context

Motivación y alcance: `proposal.md`. Decisiones de Oscar en esta conversación: lectura SUPPORT/ADMIN con `order:read-any`, recuperación solo ADMIN con `order:retry-compensation`, un único `OrderCheckoutProgressed` v1 y todos los pasos de recuperación, incluido motivo de rechazo en la vista.

### Inventario observado

| Paso | Existe hoy | Falta en esta entrega |
|---|---|---|
| Pedido creado | `Order.place` → `OrderPlaced`, outbox y Kafka | Nada del contrato existente |
| Inicio de SAGA | `StartCheckoutService`, `checkout_saga` y reserva durable | Evento histórico CHECKOUT_STARTED |
| Reserva aceptada/rechazada | Respuestas v1 de Inventario, guards en `CheckoutSaga.on` | STOCK_RESERVED/STOCK_REJECTED en el historial del pedido |
| Cobro capturado/rechazado | Respuestas v1 de Pagos | PAYMENT_CAPTURED/PAYMENT_DECLINED en ese historial |
| Timeout de Inventario/Pagos | Dominio y `HandleCheckoutTimeoutService` | Hecho de timeout y comienzo de compensación |
| Anulación/liberación | Comandos y respuestas existentes | Comienzos, confirmaciones y reintentos históricos |
| Atasco | Persistencia y alerta ERROR AFTER_COMMIT | COMPENSATION_STUCK durable en el historial |
| Relanzamiento | `CheckoutSaga.on(RetryCompensation)` probado en dominio | Caso de uso transaccional, autorización y HTTP |
| Confirmación/rechazo | `CheckoutCommandProcessor`, OrderConfirmed/OrderRejected | Conservar contratos; no duplicar efectos |
| Estado del cliente | PENDING/PAID/REJECTED, consulta desde Mongo | Solo el motivo de rechazo falta |
| Motivo | OrderRejected.payload.reason, SAGA | `OrderEventMessage.Payload` no lo mapea; `OrderProjectionEvent` y detalle no lo conservan |
| Historia de detalle | `$addToSet` de `{status, at}` | Tipo/identidad del evento y progreso operativo |
| Consumidores | Mappers de ordering y Catálogo ignoran tipo v1 desconocido | Demostrar compatibilidad; detalle debe tratar el nuevo tipo |

Fuentes: `ordering/domain/checkout/CheckoutSaga.java`, `application/{StartCheckoutService,HandleCheckoutReplyService,HandleCheckoutTimeoutService,CheckoutCommandProcessor}.java`, `infrastructure/adapters/{out/events/OrderEventsAdapter,out/messaging/OutboxKafkaRelay,in/messaging/OrderProjectionEventMapper,out/readmodel/OrderDetailProjector}.java`, `catalog-service/.../in/messaging/OrderEventMessageMapper.java` y `docs/events.md` (tabla de rechazo: detalle sin motivo).

Los specs actuales posponen expresamente la exposición del motivo. El requisito «Consulta del estado rechazado sin exponer el motivo» se retira con REMOVED, Reason y Migration; se añade «Consulta del estado rechazado con su motivo». Su escenario y el @DisplayName de OrderRejectedQueriesIT pasan a «Detalle de un pedido rechazado incluye su motivo», conservando propiedad, aislamiento, campos previos y el escenario de filtro de listado sin motivo.

## Goals / Non-Goals

**Goals:** cambios aditivos; separación entre versión de pedido y de SAGA; consultas reproducibles; comando autoritativo contra estado de escritura; garantías comprobables con los recursos comunes existentes.

**Non-Goals:** nuevas tablas/colecciones/índices, nuevo contexto de Atención, nuevos puertos entre contextos, nuevas dependencias, cambios de plazos, políticas de error, claims o gateway. No reinterpretar H4, H7 o H8, ni rellenar hechos intermedios que nunca fueron persistidos.

## Decisions

### 1. Eventos del agregado coordinador, no transiciones falsas de Order

Añadir un evento de dominio `ordering.domain.event.OrderCheckoutProgressed`, su interfaz sellada `CheckoutEvent` y un vocabulario `CheckoutStep` en `domain.checkout`. Lo crea únicamente `CheckoutSaga`, en los guards que aceptan un avance, con el `Instant` recibido. Cola privada, copia inmutable y `pullEvents()` que vacía la cola; `restore` comienza vacío. No convertirlo en una variante de `OrderEvent`: ese stream sellado pertenece a `Order`, no al coordinador. El adaptador distribuye CheckoutEvent con switch exhaustivo sin default.

La aplicación publica por un único puerto `domain.port.PublishCheckoutEvents` solo si hay eventos. El puerto recibe un record de dominio con versión confirmada de SAGA y lote de eventos; no tipos transaccionales. `CheckoutSagaStore.save` ya devuelve la nueva versión: reutilizar ese resultado, sin añadir columnas. Los servicios de inicio/respuesta/timeout y el nuevo relanzamiento siguen usando los wrappers transaccionales de `config`.

Orden de una operación: cargar → aplicar dominio → extraer comandos/eventos → descartar no-op → CAS de SAGA → registrar progreso → aplicar comandos locales y encolar remotos → commit. El registro de progreso precede a OrderConfirmed/OrderRejected de la misma operación. Al iniciar: OrderPlaced ya está registrado antes de iniciar SAGA; registrar CHECKOUT_STARTED y reserva junto al resto.

No agregar otro parámetro a un constructor que ya tiene cinco. En `StartCheckoutService`, agrupar política y reloj en un record de contexto de aplicación y actualizar todos los llamadores normales. Si aparece un guardián que depende de una firma que deba cambiar, detener apply para decisión humana, sin sobrecarga de compatibilidad.

### 2. Vocabulario y orden dentro de cada avance

Todos los eventos de una operación llevan el **estado posterior a la decisión completa**, misma `sagaVersion` y fecha, y `stepIndex` 0 o 1, en el orden siguiente:

| Entrada aceptada | Pasos emitidos | Estado posterior |
|---|---|---|
| Inicio nuevo | CHECKOUT_STARTED | RESERVING_STOCK |
| StockReserved esperando reserva | STOCK_RESERVED | CAPTURING_PAYMENT |
| StockRejected esperando reserva | STOCK_REJECTED | FAILED |
| PaymentCaptured esperando cobro | PAYMENT_CAPTURED | COMPLETED |
| PaymentDeclined esperando cobro | PAYMENT_DECLINED, RELEASE_STARTED | RELEASING_STOCK |
| Timeout esperando reserva | INVENTORY_TIMEOUT, RELEASE_STARTED | RELEASING_STOCK |
| Timeout esperando cobro | PAYMENT_TIMEOUT, REFUND_STARTED | REFUNDING_PAYMENT |
| PaymentRefunded aceptado, incluso desde atasco | PAYMENT_REFUNDED, RELEASE_STARTED | RELEASING_STOCK |
| StockReleased aceptado, incluso desde atasco | STOCK_RELEASED | FAILED |
| Timeout compensación con presupuesto | COMPENSATION_RETRIED | Estado conservado, contador aumentado |
| Timeout de cuarto envío | COMPENSATION_STUCK | COMPENSATION_STUCK |
| RetryCompensation desde atasco | COMPENSATION_RELAUNCHED, REFUND_STARTED o RELEASE_STARTED | Paso conservado reactivado |

Motivos: los cinco valores de `CheckoutFailureReason`; no incorporar RESERVATION_CANCELLED. El mapper actual sigue traduciéndolo a INVENTORY_TIMEOUT. Payload incluye `retries`, `compensationStep` y `deadline` del snapshot posterior, no información consultada a participantes.

Duplicados fuera de estado, plazos no vencidos y reinicios compatibles: cero eventos, cero guardados por no-op. Conflicto CAS: revierte también todos los eventos. **Excepción existente preservada:** PaymentCaptured tardío puede reiterar una anulación sin cambiar el snapshot; esa solicitud idempotente no se presenta como un nuevo avance PAYMENT_CAPTURED y no se publica progreso ficticio. Esta entrega no añade una garantía de deduplicación de recepciones por eventId al orquestador ni cambia esa política económica.

Alternativas descartadas: un contrato por paso (más contratos para la misma necesidad), eventos de participante copiados literalmente (no identifican el pedido ni el estado de coordinación), decidir pasos en `@Bean`/adaptadores (duplica la máquina de estados).

### 3. Sobre, persistencia y relay sin otra secuencia de pedido

Contenido exacto del contrato: `person/api/events/order-checkout-progressed.v1.{schema,example}.json`. Cambios exactos de documentación: `person/docs-events.md`.

- Sobre habitual: eventId, type, version=1, occurredAt, orderId, aggregateVersion, payload.
- `aggregateVersion` **observa** la versión actual de Order antes de los efectos locales. No consume versión; CHECKOUT_STARTED, STOCK_RESERVED y PAYMENT_CAPTURED pueden observar 1. No se usa para ordenar el progreso.
- Payload: sagaId, sagaVersion, stepIndex, step, state, retries; reason, compensationStep y deadline según el estado. Ningún dato personal, línea, importe, token o texto remoto.
- Nuevo adaptador `CheckoutEventsOutboxAdapter` en `out/events`, mapper estático dedicado y puerto anterior. Inserta en `outbox_event` existente, `event_type='order.checkout-progressed.v1'`, payload interno equivalente y message completo; event_id se genera una vez al insertar.
- El adaptador obtiene la versión de Order mediante SQL parametrizado propio de ordering, sin cargar otro agregado ni otro contexto. No encontrar el pedido falla la operación; no se inventa una versión.
- No se modifican V12/V15/V19 ni se crea migración. La tabla admite varios registros por aggregate_version; no tiene unicidad por esa columna.

`OutboxKafkaRelay.claim` hoy excluye solo versiones inferiores: dos relays podrían adelantar pasos de igual versión. Ampliar el predicado de anterior pendiente a:

```sql
previous.aggregate_version < e.aggregate_version
or (previous.aggregate_version = e.aggregate_version and previous.id < e.id)
```

Conservar paréntesis dentro del NOT EXISTS, el resto de condiciones, ORDER BY por agregado/versión/id, límite, lock SKIP LOCKED, envío con espera de ACK y marcado en la misma transacción. Así reclama a lo sumo el primer pendiente de cada pedido. Las escrituras de una SAGA se serializan por CAS/lock hasta commit y las transiciones de Order conservan orden de versión; no se usa BIGSERIAL como reloj global ni como garantía entre pedidos.

Alternativas descartadas: incrementar Order por telemetría (rompe ETag y los contratos 1→2), usar sagaVersion en aggregateVersion (colisiona con confirmaciones), nuevo outbox o nueva columna de secuencia (innecesario).

### 4. Detalle, historia y motivo en la vista existente

Mantener `history` de estados y la entrada `OrderProjectionEvent` existentes para no reescribir todos los proyectores/fixtures. Añadir al mismo `order_details` los campos `eventHistory` y `checkout` (subdocumento de progreso), más metadatos de rechazo versionados. No nueva colección ni array en Catálogo.

Añadir puertos de aplicación `ProjectOrderSupport` y `OrderSupportQuery`, y records propios `OrderSupportProjectionEvent` y `OrderSupportDetail`, con subrecords para agrupar cabecera/progreso en un máximo de cinco campos por record/constructor. Son datos de lectura, **no** eventos de dominio ni `CheckoutProgress`/`CheckoutState` importados al adaptador readmodel. Usar vocabulario validado en la frontera y strings en DTOs de lectura.

El listener de detalle existente recibe ambos puertos. Un mapper dedicado traduce el sobre:

- Para conservar todos los campos del payload sin convertir el record de transporte en un constructor gigante, `OrderEventMessage.payload` pasa a `JsonNode` (solo infraestructura). El mapper existente convierte ese nodo a su payload de ciclo de vida antes de aplicar sus validaciones actuales; el mapper de soporte valida y extrae la forma nueva sin casts unchecked ni reflexión propia. Actualizar los constructores de fixtures de `OrderProjectionEventMapperTest`, conservando cada caso previo. No cambiar `OrderProjectionEvent` ni la clase/configuración del deserializador del consumidor.
- Revisión autorizada por la persona: la construcción predeterminada de JsonNode dentro de `JacksonJsonDeserializer` convierte los decimales a double ANTES del mapper; `99999999999999999.99` termina como `100000000000000000`. El test que lo detecta permanece intacto. Se anota exclusivamente el componente `payload` de `OrderEventMessage` con un deserializador local que usa un ObjectReader privado de JsonNode con `USE_BIG_DECIMAL_FOR_FLOATS`, directamente sobre el parser original. Ese reader no es un bean, no se publica ni modifica el mapper global o compartido. Los enteros del payload se validan exactamente, sin coerción ni redondeo; fracciones incluso próximas a un entero no pasan. Las versiones `version` y `aggregateVersion` del mismo sobre llevan lectura local integral para impedir la coerción predeterminada de Jackson de fracciones a int. No cambian las firmas ni los rangos contractuales, y los errores quedan en la frontera antes de cualquier escritura.
- No modificar `application*`, propiedades/clase de `JacksonJsonDeserializer`, beans compartidos ni políticas Kafka. Probar el sobre con `JacksonJsonDeserializer` y las mismas propiedades de tipo predeterminado y omisión de cabeceras de producción: importe exacto hasta `OrderProjectionEvent`, versiones máximas válidas y rechazo de fracciones en versiones del sobre y posición del progreso. No usar reflexión propia, casts unchecked ni supresiones.
- Validar ambas traducciones antes de cualquier escritura: un evento normal inválido en el mapper existente no debe dejar metadatos nuevos antes de ir al DLT. Los errores permanentes nuevos usan OrderProjectionRejectedException, ya catalogada; no editar políticas protegidas.
- Siete tipos previos: proyectar primero metadatos/historia de soporte, luego invocar el proyector de detalle existente. El rechazo escribe reason/sagaId/version antes de que el estado/version de detalle pueda alcanzar esa versión.
- Tipo nuevo: proyectar exclusivamente soporte/progreso; **no** pasar un estado de SAGA al proyector de estados de Order.
- El listener solo traduce y llama puertos, sin transacciones, repositorios o decisiones.
- Resumen y ventas diarias conservan la omisión del tipo nuevo; Catálogo conserva `Optional.empty()`. Tests con ejemplo exacto, campos adicionales y duplicado para los cuatro.

`OrderSupportProjector` asegura esqueleto sin marcar snapshotComplete. Añade entradas deterministas mediante `$addToSet` con eventId, type, occurredAt, aggregateVersion y detalle de progreso/rechazo; un reenvío genera el mismo subdocumento. Completa historia aun si es antigua. Actualiza `checkout` completo solo si `(sagaVersion, stepIndex)` es superior o no existe; filtro de versión y actualización en una operación. `state`, `sagaVersion`, `stepIndex`, motivo, contador, paso y plazo se escriben juntos. Al pasar a un estado sin motivo/plazo/paso, retira esos campos antiguos, no los deja pegados.

El rechazo se conserva junto a su versión. Un rechazo antiguo no sustituye metadatos de una versión superior; al leer, solo se entrega `rejectionReason` si el estado es REJECTED y la versión de esos metadatos coincide con la versión visible del pedido. Un duplicado puede completar metadatos ausentes. Se conserva snapshot sin filtro de versión y actualización de estado/version al final del proyector existente. Si falla cualquier escritura Mongo, el listener no termina y su offset no se confirma: la reentrega es idempotente. No existe atomicidad PostgreSQL–Mongo.

Para HTTP del cliente añadir `rejectionReason` opcional en `OrderDetailResponse`, omisión real fuera de REJECTED, no null añadido a los cuatro estados caracterizados. Agrupar en `OrderDetailWithNames` los metadatos de lectura en un record para no superar cinco parámetros; actualizar mapper Mongo, servicio, mapper web y sus tests. No sobrecargas antiguas. No modificar `OrderDetail` de los comandos.

El JSON nuevo es aditivo y no cambia status, lines, catalogAvailable ni permisos. No añadir `processingStatus`: la correspondencia PENDING/PAID/REJECTED ya existe. Actualizar `OrderRejectedQueriesIT`/`OrderRejectedProjectionIT`: sus aserciones anteriores «sin motivo» dejan de ser el contrato, sin quitar sus comprobaciones de propiedad y aislamiento.

### 5. Consulta de soporte enteramente CQRS

`GetOrderSupportUseCase` → `GetOrderSupportService` → `OrderSupportQuery`, implementado por un adaptador Mongo en `out/readmodel`. `OrderSupportController` y mapper web dedicado; decorador público no final `AuthorizedGetOrderSupportUseCase` con `hasAuthority('order:read-any')`. No leer CheckoutSagaStore ni outbox desde GET, tampoco para «completar» una respuesta.

GET `/api/orders/{id}/support`, sin body ni customerId de entrada:

```json
{
  "id": "1f0a0fbb-2f6a-4b6e-9b42-6f6c2b8f5c11",
  "status": "PENDING",
  "history": [
    {
      "eventId": "3bbf34f2-a3b8-48e3-9a48-447c406e78b2",
      "type": "OrderCheckoutProgressed",
      "occurredAt": "2026-12-07T10:15:30Z",
      "aggregateVersion": 1,
      "checkout": {
        "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
        "sagaVersion": 7,
        "stepIndex": 0,
        "step": "COMPENSATION_STUCK",
        "state": "COMPENSATION_STUCK",
        "retries": 3,
        "reason": "PAYMENT_TIMEOUT",
        "compensationStep": "REFUND_PAYMENT"
      }
    }
  ],
  "saga": {
    "sagaId": "713be12a-bf25-40d8-9297-309c3f670932",
    "sagaVersion": 7,
    "state": "COMPENSATION_STUCK",
    "retries": 3,
    "reason": "PAYMENT_TIMEOUT",
    "compensationStep": "REFUND_PAYMENT"
  }
}
```

Historia ordenada para presentación por versión observada del pedido, evento de ciclo de vida antes de progreso que observa esa versión y, entre pasos, sagaVersion/stepIndex; fecha y eventId desempatan. Así OrderPlaced precede CHECKOUT_STARTED aun con la misma fecha. La fecha la decide el dominio con Clock inyectado; un reloj que retrocede no autoriza retroceder el progreso ni reordenar sus pasos lógicos. No se promete orden causal entre pedidos.

Una vista inexistente/id inválido → 404 order-not-found; esqueleto existente → 503 order-projection-pending con Retry-After: 1. No esperar bloqueando. No añadir minVersion al endpoint nuevo. El endpoint existente conserva su semántica de minVersion de Order, no de SAGA.

Historia previa: si no hay `eventHistory`, devolver las entradas de `history` como `{legacy:true,status,occurredAt}` sin inventar tipo/eventId. Si hay historia enriquecida y entradas antiguas no cubiertas por tipo/estado/fecha, incorporar también esas entradas legadas sin duplicar las que ya están representadas. `saga:null` significa «sin información proyectada», tanto para legado sin SAGA como para compras previas sin eventos de progreso. Mostrarlo así en OpenAPI; no afirmar «no existe compra». No backfill de pasos ni consulta SQL para distinguir esos casos. Al reconstruir desde Kafka se recuperan metadatos históricos efectivamente presentes; la pasada legada conserva sus estados originales.

Alternativas descartadas: GET directo a checkout_saga (excepción al ADR 0018 innecesaria), escanear Kafka por HTTP (no es modelo de consulta), nuevo modelo/consumidor con grupo propio (el detalle existente basta).

### 6. Comando administrativo contra el estado autoritativo

`RetryCheckoutCompensationUseCase`/`RetryCheckoutCompensationService`: recibe orderId, carga por `CheckoutSagaStore.loadByOrderId`, exige COMPENSATION_STUCK como precondición del comando HTTP y llama `saga.on(new RetryCompensation(saga.sagaId()), clock.instant())`. El dominio conserva su no-op fuera de estado para otros usos; el servicio HTTP lo traduce a conflicto antes de invocarlo. Usa la misma secuencia CAS → historial → processor y un wrapper con TransactionTemplate en config. Devuelve un resultado de aplicación, nunca el agregado.

Controlador `CheckoutCompensationController`; advice propio `CheckoutSupportExceptionHandler` limitado a este controlador y `OrderSupportController`, que también traduce ausencia/proyección pendiente. POST `/api/orders/{id}/checkout/compensation-retry` sin body:

| Resultado | HTTP y respuesta |
|---|---|
| Commit de recuperación | 202, cuerpo vacío, Location `/api/orders/{id}/support` |
| Id inválido, pedido inexistente o sin SAGA | 404 `order-not-found` |
| SAGA no atascada (incluida segunda petición secuencial) | 409 `checkout-compensation-not-stuck` |
| Conflicto optimista con respuesta u otro relanzamiento | 409 `checkout-conflict` |
| Almacenamiento no disponible | 503 `checkout-unavailable`, Retry-After: 1 |

Todos los types llevan `https://api.master-acdc.dev/problems/`. Un advice propio limitado al nuevo controlador traduce únicamente excepciones concretas; no captura RuntimeException/Exception. No cambia la política Kafka ni confunde conflicto con error de negocio del participante. Controlador no llama puertos de salida.

Decorador `AuthorizedRetryCheckoutCompensationUseCase`, público no final, `hasAuthority('order:retry-compensation')`. Ruta bajo `/api/orders/**` ya protegida por Bearer: no necesita editar HttpSecurityConfiguration, gateway ni CSRF. Ningún header/body admite customerId ni estado/paso destino. ADMIN puede recuperar un pedido ajeno; su permiso específico es global para este comando, no hereda permisos CUSTOMER.

### 7. Propuestas PERSONA y matriz literal

Archivos de `person/` son **planificación**, no código activo. Aplicar solo tras revisión humana y antes del productor:

- Par contractual nuevo y `person/docs-events.md`, con reemplazos exactos de las frases vigentes y sección completa nueva.
- `person/role-permissions.md`: cambio exacto de Role y expectativas exactas de RoleTest/conversor, sin claims nuevos.
- `person/security-matrix.md`: inserciones exactas en SecurityMatrixIT/Support; `person/SecurityMatrixCheckoutOperations.java.proposed`: auxiliar completo sin supresiones para que la persona lo añada junto a la matriz. Los tests nuevos se ejecutan desde SecurityMatrixIT, sin otro contexto.
- `person/architecture.md`: cambios mínimos exactos del workspace (relación existente de soporte y nueva relación de ADMIN) y procedimiento humano de OpenAPI. No ADR nuevo ni cambio de frontera.

No copiar SecurityMatrixIT completo: tiene una supresión PMD aprobada. No copiar CheckoutSagaStoreAdapter completo: contiene SQL legado concatenado con lista blanca. Ninguno de esos permisos locales se reproduce dentro del change.

## Reglas de arquitectura

- ADR 0013: soporte permanece en Pedidos; no crea el contexto futuro de Atención. Shared kernel intacto.
- ADR 0014/0021: no nuevos puertos entre módulos; Inventario/Pagos solo por canales actuales. Nadie lee sus tablas ni documentos.
- ADR 0018: GET de cliente y soporte → puertos de consulta de `ordering.application.port` → Mongo. readmodel solo importa los cuatro valores de dominio catalogados; nunca CheckoutSaga, CheckoutState, CheckoutProgress, eventos de dominio ni domain.port.
- Domain ← Application ← adaptadores ← config; dominio/aplicación sin Spring, Jackson, Kafka o HTTP. Eventos records en domain.event creados por el agregado. Publicación Kafka solo en out.messaging; out.events solo persiste.
- Entradas HTTP solo casos de uso; decoradores autorizan antes de cargar recursos. Adaptadores no se llaman entre sí; config los conecta por puertos. Mappers dedicados, estáticos, final y sin estado.
- Identity deriva permisos del Role existente sin depender de ordering.application ni publicar una API nueva. Catálogo consume su propio DTO sin imports de ordering.
- Guardianes existentes que se ejecutarán sin modificar: HexagonalArchitectureTest, ContextMapTest, ModuleBoundariesTest, TableOwnershipTest, OrderingReadModelArchitectureTest, OrderingKafkaArchitectureTest y AuthorizationArchitectureTest.
- Workspace: mismos componentes/containers; actualizar únicamente relaciones justificadas por los nuevos controladores. Diagramas se regeneran por export, no a mano.

## Risks / Trade-offs

- [Consistencia eventual] → GET devuelve último estado proyectado, no el vivo; POST decide exclusivamente con la SAGA autoritativa. Location no promete que el GET ya haya cambiado.
- [Historia anterior incompleta] → no inventar pasos; saga null explícitamente desconocida hasta recibir progreso. Un atasco anterior sin evento podrá recuperarse por POST y se proyectará entonces.
- [Historia creciente/16 MB] → se conserva el límite operativo previo del detalle: no recortar ni borrar historia silenciosamente. Esta entrega no añade paginación ni colección nueva; si el volumen real exige otro modelo, necesita decisión humana antes de cambiarlo.
- [Más filas y predicado del relay] → conservar lote y bloqueo; probar varios relays e igual versión. No añadir índices sin decisión humana.
- [Dos escrituras Mongo por evento] → ambas idempotentes, metadatos antes de estado/version y offset solo al terminar; tests de fallo entre ellas y replay. La vista puede ser transitoriamente parcial, nunca esqueleto HTTP 200.
- [Reinicio sin productor antiguo] → consumidores primero. Un rollback de binario puede dejar progreso congelado; comunicarlo y no borrar eventos.
- [Fixtures comunes sensibles] → no tocar IntegrationTest*, configuración o guardianes para facilitar tests; usar spies existentes y auxiliares de la matriz. Cualquier necesidad nueva de esa base exige PERSONA.
- [Verificación pendiente] → esta propuesta no ejecuta código ni demuestra aún los escenarios. `test-plan.md` distingue tests existentes y previstos.

## Migration Plan

1. PERSONA aplica contratos, documentación y permiso con sus expectativas; los siete pares previos se comparan byte a byte con la base anterior al change.
2. Implementar/desplegar consumidores y lectura de metadatos con las pruebas de compatibilidad; productor nuevo aún no activo. Misma configuración y grupos.
3. Desplegar dominio/publicador y relay corregido juntos; comenzar a registrar pasos nuevos sin migración de datos. Registrar nuevo evento en la misma transacción, no mediante after-commit.
4. Exponer GET y POST con sus decoradores. No backfill SQL de transiciones ni cambio manual de SAGA.
5. Reproducir el grupo de detalle solo si se decide recuperar metadatos históricos conservados; pausa/drenaje y replay según ADR 0018, sin borrar outbox ni repetir efectos de negocio.
6. Regenerar OpenAPI mediante OpenApiExportIT en homelab; PERSONA copia el generado a api/openapi.yaml. Spectral/oasdiff deben aceptar adición; no preparar aceptación incompatible.
7. Ejecutar IT de ordering e identity completos y compatibilidad de Catálogo, secuencialmente en homelab, timeout 2400000 ms. Verify --fast lo ejecuta el harness; --full lo ejecuta PERSONA. No archivar ni sincronizar.
8. Rollback: detener/desplegar binario anterior sin borrar campos Mongo/outbox/contratos. Los consumidores antiguos ignoran el octavo tipo; la funcionalidad de soporte puede quedar indisponible o congelada. Mantener eventos para replay posterior y retirar la exposición de los endpoints nuevos junto con el binario, no relajar permisos.
