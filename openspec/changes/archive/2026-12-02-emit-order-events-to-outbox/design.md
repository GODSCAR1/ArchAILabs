# Design

## Context

Motivación y alcance: `proposal.md`. Contrato nuevo: `specs/order-event-history/spec.md`.

Observaciones del código antes de implementar:

- `Order.place` no emite evento ni tiene versión; `confirm` pasa a PAYING sin evento y `refund` pasa a REFUNDED sin evento. Solo `registerPayment` y `cancel` crean eventos.
- `CreateOrderService` guarda el pedido y reserva stock dentro de la transacción configurada en `OrderingConfiguration`; todavía no publica eventos.
- `CancelOrderService` usa un UPDATE condicional y publica sus eventos. `RefundOrderService` usa otro UPDATE condicional pero no publica.
- `ConfirmOrderService` consulta precios y llama a pagos fuera de una transacción global. `OrderPaymentJdbcAdapter` confirma por separado `startAttempt`, `abandonAttempt` y `settle`; hoy decide estados en SQL y publica al finalizar.
- `OrderEventsAdapter` conserva confirmaciones en `order_confirmation_outbox` y publica cancelaciones en memoria. Este mecanismo y `OrderCancelledListener` deben mantenerse.
- `OrderSummaryQueryAdapter` consulta resúmenes con un LEFT JOIN a `customers`; el detalle obtiene nombres actuales con `FindProductNames` y `CatalogProductNamesAdapter`. No sustituir estas lecturas por snapshots.
- `OrderApiCharacterizationIT` solo cubre PENDING en lista y detalle. Sus respuestas de comandos ya incluyen PAID, CANCELLED y REFUNDED, pero no equivalen a caracterización de ambas lecturas en esos estados.
- El mapa de contextos contiene el párrafo S21 y `TableOwnershipTest.OWNER` incluye las tres tablas CQRS. Son cambios humanos y no se tocan. Solo se crea `outbox_event` en esta entrega.
- El mapa menciona ADR 0018, pero no se encontró un fichero `docs/adr/0018*` durante la inspección. No se inventa ni edita ese ADR; las decisiones de esta entrega están explicitadas por la persona y en este diseño.

## Goals / Non-Goals

**Goals:**

- Una versión de negocio autoritativa, común a JPA y JDBC, y un evento por transición confirmada.
- Atomicidad local sin mantener transacciones abiertas durante HTTP.
- Mantener las actualizaciones condicionales y los conflictos observables existentes.

**Non-Goals:**

- No convertir el historial en fuente de reconstrucción del agregado ni añadir consumidores.
- No añadir `projection_checkpoint`, `projection_failure`, colecciones Mongo ni nuevos servicios.
- No cambiar las políticas de precios, cancelación, reserva o reembolso: H2/H4/H7/H8 y demás hotspots abiertos siguen fuera del alcance.

## Decisions

### 1. Primero medir y fijar el contrato

Antes de modificar producción o migraciones, crear `docs/lab-s21.md` y registrar mediciones reales del GET de lista PAID de un cliente con 20 pedidos y del GET de detalle de uno de ellos. Usar log SQL y conteo de peticiones WireMock a catálogo; distinguir SQL de seguridad/actor y SQL del caso de uso, con un total por petición. Excluir preparación de fixtures, emisión de tokens y actividad de jobs fuera de la ventana medida. Anotar revisión, datos, autenticación, estado del catálogo, calentamiento, comandos y referencia al log.

El número está pendiente de ejecución, no se deduce del código. `OrderSummaryProfilingIT` mide el adaptador con 7/500 pedidos y no sustituye esta medición HTTP. Reutilizar el soporte común de integración sin cambiar configuración protegida. Completar `OrderApiCharacterizationIT` con lista y detalle para los cuatro estados y ejecutarlo en verde antes de cambiar código productivo; no editar después sus JSON esperados para acomodar el cambio.

Alternativa descartada: documentar números estimados o considerar la caracterización de comandos suficiente.

### 2. Inventario completo de transiciones

| Origen → destino | Camino actual | Evento de dominio propuesto | Tipo durable estable |
|---|---|---|---|
| inexistente → PENDING | `Order.place` / creación | `OrderPlaced` | `order.placed.v1` |
| PENDING → PAYING | `confirm` / `startAttempt`, incluido cada reintento | `OrderPaymentStarted` | `order.payment-started.v1` |
| PAYING → PENDING | `abandonAttempt`: DECLINED, timeout, indisponibilidad o fallo de transporte de pagos | `OrderPaymentAbandoned` | `order.payment-abandoned.v1` |
| PAYING → PAID | `registerPayment` / `settle` | `OrderConfirmed` | `order.confirmed.v1` |
| PENDING → CANCELLED | cancelación del propietario | `OrderCancelled` | `order.cancelled.v1` |
| PAID → CANCELLED | cancelación del propietario | `OrderCancelled` | `order.cancelled.v1` |
| PAID → REFUNDED | reembolso autorizado; hoy mezcla cobro anulado y reembolso | `OrderRefunded` | `order.refunded.v1` |
| SHIPPED → REFUNDED | reembolso de un pedido enviado existente | `OrderRefunded` | `order.refunded.v1` |

No hay comando que persista una transición a SHIPPED: no se crea `OrderShipped`. Un cambio del importe o contador sin transición no genera un evento extra. Un fallo de precios anterior a `startAttempt` no persiste PAYING ni genera evento. SQL de fixtures y migración no genera historia ficticia.

Un rechazo de pago deja creación v1, inicio v2 y abandono v3; un reintento autorizado añade inicio v4 y confirmación v5. Timeout e indisponibilidad conservan la clave y el contador actuales; DECLINED aumenta el contador. La versión del agregado no es el contador de intento.

### 3. Dominio propietario de estados, eventos y versiones

Añadir versión positiva a `Order`: `place` inicia en 1 y crea `OrderPlaced`; cada transición válida incrementa exactamente una vez y crea su evento con esa versión. Añadir la operación de negocio de abandono en `Order`, con precondición PAYING. `restore` acepta la versión persistida y no genera eventos. Usar incremento comprobado para no envolver el entero.

Inyectar `Clock` en servicios y pasar instantes al agregado: el dominio no usa el reloj global. Agrupar datos de creación y metadatos en records de dominio cuando sea necesario para respetar el límite de cinco parámetros. No añadir constructores ni overloads de compatibilidad para esquivar guardianes.

Todos los eventos recién creados tienen `aggregateVersion` y momento de ocurrencia completos. En `OrderConfirmed` conservar `orderId` y `productIds`; en `OrderCancelled`, `orderId` y `lines`. Sus extensiones son aditivas y opcionales para consumidores de datos anteriores: no exigir los nuevos campos al leer una representación antigua, ni renombrar los existentes. La escritura nueva siempre informa versión y momento; no se inventan para un evento antiguo. No hay consumidor del nuevo historial en esta entrega.

Alternativa descartada: inferir eventos de UPDATEs o generar sus versiones en el adaptador, porque desplaza reglas fuera del agregado.

### 4. Transacciones cortas y compare-and-set de la versión

Creación, cancelación y reembolso guardan estado/versión y publican `pullEvents()` mediante `PublishOrderEvents`, solo si hay eventos, dentro de la misma transacción de aplicación ya ensamblada en infraestructura.

Para pagos, separar las tres fases locales de la orquestación HTTP: un puerto de entrada de aplicación para fases de pago, implementado por un servicio de aplicación, carga el agregado en cada fase, ejecuta su transición, persiste y publica. Infraestructura envuelve cada fase con su `TransactionTemplate` configurado en `infrastructure/config`. El orquestador de confirmación llama a inicio, después a la pasarela sin transacción activa, y finalmente a confirmación o abandono; precios también siguen fuera de transacción. No abrir una transacción alrededor de todo `confirm`.

`OrderPayments` sigue siendo el puerto de negocio para importe e intento. Sus adaptadores persisten valores decididos en el dominio, no eligen estados ni crean eventos; retirar de `OrderPaymentJdbcAdapter.settle` la publicación que pase al servicio, para no duplicarla. Conectar puertos desde configuración, nunca un adaptador con otro.

Cada UPDATE de transición compara id, alcance cuando corresponda, estado permitido y versión anterior; escribe el estado y la versión nueva juntos. La versión que sale en el evento y el resultado es la escrita. Conservar los rechazos de negocio actuales si el UPDATE no afecta una fila; no emitir evento perdedor. Cancelación y reembolso concurrentes no pueden ambos ganar. Persistir importe/contador con su transición en la misma fase.

No usar `@Version` como generador automático: JPA podría incrementar por flush y JDBC no comparte esa semántica. Mapear explícitamente la versión en `OrderJpaEntity` y `OrderPersistenceMapper`; no sobrescribirla mediante un guardado JPA posterior a un UPDATE JDBC.

Si falla escritura/serialización/publicación, propagar el fallo para revertir esa fase. Si falla la fase final tras autorizar, permanece PAYING con el evento de inicio ya confirmado. Revertir el abandono también deja PAYING; no borrar el inicio ni simular PENDING. No se cambia aquí la estrategia de recuperación de estos fallos.

Alternativas descartadas: transacción global a través de HTTP, triggers de eventos y publicación posterior al commit, porque rompen respectivamente la frontera remota, el dominio o la atomicidad.

### 5. Nombres capturados sin acoplar la creación a la disponibilidad del catálogo

Reutilizar `FindProductNames` y su adaptador HTTP degradable para una consulta por lote al crear, antes de abrir la transacción de reserva y persistencia. Validar cuerpo y autorización antes de esa consulta; mantener la precedencia de errores. Una respuesta incompleta o fallo deja null en cada nombre ausente, sin consultar precios ni decidir stock con catálogo o cache.

Añadir un puerto de salida local para consultar el nombre del cliente y un adaptador de persistencia que consulte `customers.name`, la misma representación usada hoy en la lista. No consultar Identidad ni crear un puerto entre contextos; cliente ausente significa null, no excepción. El identificador sigue viniendo de la cuenta autorizada.

Pasar al agregado un snapshot inmutable con nombres y placedAt para construir `OrderPlaced`. No añadir columnas de nombres a `orders` ni `order_lines` solo para este evento: el snapshot queda en su payload durable. Las lecturas de lista y detalle conservan sus consultas y los nombres actuales.

Alternativas descartadas: un lookup por línea (N+1), reutilizar nombres históricos en GET o requerir un catálogo disponible para crear.

### 6. Outbox append-only y payload explícito

Nueva migración Flyway posterior a V11 (usar la siguiente versión libre al aplicar):

```sql
ALTER TABLE orders ADD COLUMN version INT NOT NULL DEFAULT 1;
CREATE TABLE outbox_event (
    id BIGSERIAL PRIMARY KEY,
    aggregate_id UUID NOT NULL,
    aggregate_version INT NOT NULL,
    event_type VARCHAR NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

El índice de la PK satisface el índice por id solicitado; no duplicarlo. No añadir FK que obligue a borrar historia junto al pedido. No añadir columnas de procesamiento, purge, TTL ni tarea de borrado. El id global puede tener huecos por rollback; la consecutividad requerida es la versión por agregado, no BIGSERIAL.

`OrderEventsAdapter` inserta cada evento con JDBC parametrizado en la transacción activa del comando. Un mapper dedicado, final y sin estado, genera un payload JSON explícito con `type`, `orderId`, `aggregateVersion`, `occurredAt` y datos propios del evento; nunca usa el nombre de clase Java ni configuración polimórfica automática. Usar Jackson ya instalado y castear el parámetro JSON a JSONB sin concatenar SQL.

`OrderPlaced` añade `customerId`, `customerName`, `placedAt` y `lines` con `productId`, `quantity`, `productName`, incluidos los null explícitos. Los eventos de transición registran además estado origen y destino. `occurred_at` procede del evento; `created_at` lo asigna la base de datos.

El switch exhaustivo sobre `OrderEvent` escribe siempre el historial y mantiene los efectos previos: `OrderConfirmed` también inserta en `order_confirmation_outbox`; `OrderCancelled` también se publica en memoria. Esas escrituras y la liberación síncrona siguen en la transacción actual. El relay existente no lee ni marca ni borra `outbox_event`.

Alternativa descartada: reemplazar el outbox antiguo, porque cambia una integración ya probada y excede esta entrega.

### 7. ETag sale del resultado de aplicación, no de una consulta posterior

Transportar la versión en el resultado de aplicación de comandos y mantener el mapper web limitado a los campos actuales del cuerpo. Los cuatro controladores devuelven ETag fuerte `"N"` junto a sus status actuales (201/200). La confirmación autorizada retorna la versión de la fase final, no la del inicio ni la leída antes del HTTP.

No agregar `version` al DTO JSON ni usar una consulta posterior para construir la cabecera: otro comando podría haber avanzado el agregado. No se incorpora If-Match ni se define ETag nuevo en errores o GET. Documentar la cabecera en los controladores y regenerar contratos con el flujo existente.

### Reglas de arquitectura

Conforme a ADR 0012, ADR 0013 y ADR 0014:

- `ordering.domain` solo depende de Java, dominio y JSpecify; `application` solo de dominio y aplicación. Estados y creación de eventos viven en el agregado.
- `ordering.infrastructure` usa `inventory.api.InventoryFacade` para reserva/liberación y `inventory.api.StockProjection` desde el relay, conservando las excepciones existentes; nunca su persistencia.
- Las consultas HTTP a Catálogo y Pagos siguen en adaptadores de salida que implementan puertos de dominio, sin clientes HTTP en el core.
- El shared kernel sigue limitado a `Money`, `OrderPricing`, `PricingOrder`, `PricingLine`; no se amplía.
- Identidad sigue implementando `ordering.api`; Pedidos no importa identidad ni consulta sus tablas para los nombres.
- El nuevo lookup de cliente y todas las tablas de este cambio pertenecen a `ordering`. No hay dependencia ni puerto nuevo entre contextos, ciclos ni acceso a almacenamiento ajeno.
- Puertos son interfaces/records; los adaptadores de entrada solo usan casos de uso y resultados, no agregados ni puertos de salida. Mappers y DTO permanecen package-private; solo se expone lo necesario para ensamblar.
- ArchUnit y `TableOwnershipTest` verifican estas fronteras sin modificarse ni actualizar sus baselines. Si una firma rompe un test guardián, detenerse y pedir decisión humana.

El `workspace.dsl` ya representa outbox, Pedidos→PostgreSQL y consultas de nombres a Catálogo. Actualizar mínimamente las descripciones de fases dinámicas y referencias a archivos para reflejar los eventos en inicio/abandono, sin contenedores nuevos, reordenar vistas ni editar diagramas generados.

## Risks / Trade-offs

- [Estado o versión obsoletos al volver del HTTP] → Cargar el agregado dentro de cada fase y aplicar UPDATE condicional por versión; nunca reconstruirlo fuera de persistencia.
- [Doble publicación o evento sin estado] → Un único puerto de eventos por fase y tests de rollback en ambos sentidos, también contra fallos del outbox antiguo y del listener.
- [Los snapshots incluyen nombres personales y crecen sin purga] → Solo los datos solicitados, sin logs de payloads ni endpoint de historial; no ampliar este almacenamiento a email o credenciales.
- [Creación hace ahora una consulta remota adicional] → Una petición por lote, fuera de transacción y degradable con los timeouts ya existentes; conservar creación con catálogo caído.
- [La versión 1 anterior no tiene evento] → No rellenar historia inventada; probar migración y primer evento 2.
- [Tests comparten contenedores y un historial sin borrado productivo] → Fixtures con UUID y aserciones filtradas por agregado; no depender de tabla global vacía ni añadir borrado de producción. Ejecutar suites secuencialmente.
- [Contrato antiguo menciona exactamente un evento de confirmación] → Sigue existiendo una confirmación, pero ahora hay otros tipos de evento; no cambiar ese requisito por un conteo total de historia igual a uno.

## Migration Plan

1. Medir y documentar la línea base, completar caracterización y ejecutarla en verde.
2. Añadir migración expansiva nueva, sin editar V1–V11. El default 1 permite inserts anteriores sin columna version. Probar migración desde la anterior con varios estados y añadir consultas de invariantes en `db/checks/` para versiones positivas y coherencia del evento/payload.
3. Desplegar el escritor versionado coordinadamente: aunque el esquema sea expansivo, escritores antiguos no incrementan versión ni generan eventos. Evitar comandos durante mezcla de versiones, mediante ventana de mantenimiento hasta actualizar todos los escritores.
4. Ejecutar caracterización intacta, atomicidad, migración, concurrencia, ETag y regresión del relay; regenerar contratos y actualizar documentación.
5. Si hace falta rollback operativo, parar escrituras; conservar columna y eventos, sin migración destructiva ni borrado de filas. Volver a código antiguo rompe la garantía de historial si se reabren comandos: requiere decisión humana y reconciliación antes de reactivar el escritor versionado.

La medición y los tests de integración se ejecutan durante apply con Docker disponible; este workflow solo crea planificación.
