# ADR 0018 — CQRS en Pedidos

- Estado: aceptado por revisión del change `serve-order-queries-from-read-models`.
- Fecha: 2026-12-02.
- Relacionados: ADR 0012 (hexágono), 0013 (contextos), 0014 (integración), 0017 (servicios).

## Decisión

Los comandos conservan PostgreSQL y sus transacciones. Los GET leen exclusivamente dos
vistas MongoDB en la base `ordering`, sin cargar agregados ni contactar con Catálogo.
Identidad sigue resolviendo la cuenta por petición; ese SQL de seguridad se mide aparte.
No se añaden contextos ni puertos entre contextos (ADR 0013 y 0014).

Excepción local al ADR 0012: los puertos de consulta y de proyección se declaran en
`ordering.application.port`; no se trasladan los puertos de comandos del dominio.
Los adaptadores se conectan por esos contratos desde config.

### Vistas desde sus consultas

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Resumen | `order_summaries` | `_id=orderId` | Estado obligatorio, snapshot completo, Own/customerId o Global; lista sin paginar | Global `{status:1,_id:1}` y Own `{customerId:1,status:1,_id:1}`, ambos parciales `snapshotComplete=true` | placed, imported, payment-started, payment-abandoned, confirmed, cancelled, refunded |

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Detalle | `order_details` | `_id=orderId` | Id y propietario si Own; snapshot completo y versión mínima opcional | `_id_` único | Los mismos siete eventos `order.*.v1` |

Solo hay dos índices de filtro del resumen además de `_id_`; también se crean en
el destino configurado v2. id admite recorrido directo/inverso. Los demás campos
(customerName, lineCount, totalUnits) se ordenan en memoria sobre toda la lista
filtrada, siempre con id ASC para desempatar: O(n log n), memoria O(n).
La caracterización fija nulos, nombres y desempates; no se promete equivalencia
universal entre la collation de PostgreSQL y la comparación Java, especialmente
para acentos, mayúsculas y alfabetos fuera de esos casos.

### Ventas brutas diarias

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Contribución | `daily_sales_contributions` | `_id=orderId` | Agregado por `saleDay` | `{saleDay:1}` | confirmed con importe |
| Ventas | `daily_sales` | `_id=YYYY-MM-DD` UTC | Fila por día con ventas | `_id_` | confirmado por la contribución |

Cada confirmación válida aporta una contribución inmutable por pedido con
`$setOnInsert`; después se agrega el día completo y se actualizan juntos
`paidOrderCount` y `totalAmount` con `$set`. No se usan arrays crecientes,
`$inc`, `$push`, `save` ni reemplazos. El día es la fecha UTC de `occurredAt`,
nunca la de creación ni la de proceso. Los importes son `Decimal128` y conservan
la precisión decimal; cero cuenta como pedido y los importes negativos, no
numéricos o fuera de `NUMERIC(19,2)` se rechazan.

Las cancelaciones y reembolsos no restan ventas brutas. Reprocesar un evento o
recibir confirmaciones antiguas después de otras transiciones converge al mismo
resultado. Una confirmación sin importe, o con importe inválido, no suma y deja
una incidencia en `projection_failure` con código saneado
(`missing-confirmed-amount` o `invalid-confirmed-amount`). El progreso es
independiente (`daily-sales`); V14 añade solo esa fila de checkpoint y la
reconstrucción exige pausa, drenaje y replay desde `outbox_event`. Un fallo de
almacenamiento no avanza el checkpoint ni se clasifica como evento inválido.

### Consistencia y snapshots

La consistencia es eventual e independiente por vista. Objetivo operativo del lab:
converger en 5 s en operación sana (2 s de elegibilidad, intervalo 1 s y procesamiento),
no SLA durante caída. No hay respaldo SQL ni espera bloqueante por petición.
`minVersion` positivo hasta Integer.MAX_VALUE devuelve una vista completa al menos
en esa versión o 503 `order-projection-pending`, con `Retry-After: 1`.
Se conserva 404 para id inválido, scope None o propietario conocido ajeno.
Own siempre filtra por customerId; una consulta adicional solo de propiedad puede
distinguir ajeno de ausencia. Ausencia total con minVersion devuelve 503 indistinguible.

Cliente, nombres de producto, líneas y fecha son snapshots inmutables.
`catalogAvailable` indica nombres capturados en todas las líneas, no disponibilidad
actual de Catálogo; imported siempre es false. No se añade versión ni historial
al JSON HTTP: los comandos ya entregan su versión mediante ETag.
Este cambio semántico requiere revisión humana aunque oasdiff acepte el esquema.

### Proyección reintentable

1. Asegurar esqueleto por id con `$setOnInsert`, versión 0 y snapshot incompleto.
   Un DuplicateKey concurrente permite continuar, no omitir los demás pasos.
2. placed/imported completa atómicamente un snapshot ausente, sin filtro de versión:
   cliente, nombres, líneas, fecha, métricas y marca completa juntos.
3. Detalle añade `{status, at}` con `$addToSet`, incluso para eventos antiguos;
   la fecha procede de occurredAt, nunca del reloj de consumo.
4. Estado y versión se actualizan juntos al final con id y `version < aggregateVersion`.
   Un evento antiguo no retrocede el estado ni impide completar snapshot/historial.

No usar save/reemplazo, `$inc` ni `$push`. Confirmed v3 seguido de placed v1 deja
ambas vistas completas en PAID/v3. Historia es conjunto lógico, no orden de llegada.
No se trunca silenciosamente si se alcanza el límite de documento Mongo.

### V13 e historia antigua

V13 añade checkpoints independientes y fallos saneados; V12 no cambia.
Importa exactamente una vez cada pedido sin placed ni imported, aunque tenga
transiciones posteriores. Envelope y payload imported usan versión 1.
Si existe evento v2, su fromStatus es el estado inicial; sin eventos se usa el
estado actual. Conserva cliente/nombre disponible y líneas ordenadas, incluso
arrays vacíos legados; productName queda null.

orders no conserva fecha original: placedAt es null y occurredAt es la fecha de
importación. Su entrada histórica no reconstruye la cronología original.
Una cancelación v2 gana aunque se reproduzca antes del imported PENDING/v1.
No se modifican orders/stock/versiones ni se repiten efectos del relay.
Esta importación es el origen de los snapshots antiguos del paso 8 del lab;
las reconstrucciones posteriores solo usan outbox, no tablas ni Catálogo.

### Consumo, fallos y límites

Cada runner reclama su checkpoint con `FOR UPDATE SKIP LOCKED`, lee ids ascendentes
en lote acotado y no atraviesa el primer id visible con menos de 2 s.
TransactionTemplate en config mantiene el lock hasta confirmar progreso.
Mongo no comparte la transacción: rollback PostgreSQL repite escrituras idempotentes.
Payload inválido/tipo desconocido registra id, proyección, código saneado y fecha
de Clock inyectado, y avanza atómicamente; fallo Mongo o al registrar impide avanzar.
Nunca guardar payload ni PII como error.

`shop.projections.enabled=false` pausa sin reclamar progreso; drenar la pasada activa
antes de limpiar o reconstruir. Nombre, colección, lote y frecuencia son configuración
confiable, no entrada HTTP. Reactivar continúa desde el checkpoint.

Limitación aceptada: BIGSERIAL ordena asignación, no commits; created_at=now() data
el inicio de transacción. Un commit tardío con id ya superado puede perderse para
ese consumidor. La espera de 2 s no garantiza consumo sin pérdidas bajo commits
arbitrariamente tardíos. Mantener transacciones cortas e historial; CDC/seguimiento
de huecos exigiría otra decisión.

### Despliegue, reconstrucción y rollback

Detener comandos durante importación/despliegue; migrar V13, crear índices,
reproducir desde 0, comprobar fallos y snapshots antes de reabrir.

- Resúmenes v2: consumidor con nombre `order-summaries-v2`, colección
  `order_summaries_v2` y checkpoint 0, conservando el original activo. Pausar comandos,
  alcanzar horizonte común y comparar documento a documento por id antes de cambiar
  el destino de lectura mediante configuración. No borrar ni renombrar el original.
- Detalle: pausar/drenar, guardar contenido y horizonte, vaciar solo `order_details`,
  reiniciar su checkpoint a 0 y reactivar hasta ese horizonte; comparar historia como
  conjunto. Durante reconstrucción se conserva el contrato 404/503 sin respaldo.
- Rollback: parar proyecciones, conservar V13/outbox y volver al binario anterior,
  comunicando la reversión semántica. Para volver a vistas, reproducir y comprobar.

## Verificación

Medido el 2 de diciembre de 2026 (detalle en `docs/lab-s21.md`):

- Vistas: proyectores 7+7, runner 10, migración 3, recuperación 1,
  reconstrucción 2, índices 1 y consultas Mongo 9+2, todos verdes.
- Lecturas: `OrderApiBaselineIT` deja 1 SQL de seguridad (`user_account`), 0 SQL
  de pedidos y 0 llamadas a Catálogo; `OrderAuthorizationQueryCountIT` conserva
  120 filas con datos 0/seguridad 1; profiling N=500 usa un `find` y un `getMore`.
- Mutación: 90 mutantes, 90 KILLED, 0 supervivientes (test strength 100 %,
  cobertura de línea de las clases mutadas 93 %). El mutante que elimina el
  criterio de versión lo mata `should_keep_paid_version_when_payment_start_arrives_late`
  en ambos proyectores. El umbral en el pom es 98 (medido 100 %); el gate del
  script exige además el mutante concreto del criterio de versión.
- Arquitectura: guardián CQRS verde, `structurizr validate` correcto y diagramas
  regenerados por export. `Verify --fast` verde; `--full` queda para la revisión
  humana y el cierre de la ventana.

## Enmienda (4 de diciembre de 2026, lab S24 paso 9): transporte por Kafka

Los proyectores, sus filtros y sus vistas no cambian; cambia cómo les llegan los eventos. Sustituye a
"Consumo, fallos y límites" y a "Despliegue, reconstrucción y rollback" en lo que contradigan:

- **Consumo.** Un `@KafkaListener` por vista sobre `ordering.order-events` (grupos `order-summary-projector`,
  `order-detail-projector` y `daily-sales-projector`, desde `earliest`). El orden por pedido lo da la
  partición (clave `orderId`); desaparecen los runners, el checkpoint por proyección y el margen de antigüedad.
  Reaplicar es inofensivo: filtro de versión en resumen y detalle, contribución por pedido en ventas diarias.
- **Fallos.** Un mensaje ilegible o rechazado por el mapper va a `ordering.order-events-dlt` sin reintentos; un
  fallo de infraestructura (Mongo caído) se reintenta con backoff exponencial sin límite y nunca va al DLT, como
  antes no avanzaba el checkpoint. `projection_failure` deja de escribirse.
- **Historia fuera del topic.** Las filas de `outbox_event` con `message` nulo (anteriores a V15, importados,
  confirmaciones históricas incompletas y reembolsos anteriores al paso 10) las proyecta `LegacyOrderProjectionPass`,
  una pasada sin estado que se dispara a mano (`shop.projections.legacy-rebuild-on-startup`). Topic y pasada son
  fuentes disjuntas; el orden entre ellas no importa.
- **Pausa y reconstrucción.** Pausar es parar el servicio (o el contenedor del listener). Reconstruir una vista es
  vaciarla, mover su grupo al principio (`kafka-consumer-groups --reset-offsets --to-earliest --execute`) y arrancar
  con la pasada legada. La retención del topic es infinita (`retention.ms=-1`), así que el topic conserva toda la
  historia publicada.
- **Expandir-contraer.** `projection_checkpoint` y `projection_failure` siguen existiendo y no se leen: durante un
  despliegue gradual pueden convivir runners viejos y listeners nuevos, y un rollback retoma desde el checkpoint
  congelado. Su `DROP` (y el ajuste de `SchemaIT` y `db/checks/daily_sales_checkpoint.sql`) va en un change posterior.
  **Contraer en dos pasos (2026-12-05):** el gate de CI "tests de persistencia de la rama base contra el esquema
  nuevo" ejecuta los IT de la versión anterior, y su limpieza común vaciaba estas tablas: también los tests de la
  versión anterior cuentan como lectores. Paso 1 (PR de la deuda del lab S24): el código ya no las usa y la
  limpieza de `IntegrationTest` vacía solo las tablas de su lista que existen. Paso 2 (PR aparte): la V17 las
  borra junto con `order_confirmation_outbox` y salen de la lista.

Verificación: `project-order-events-in-ordering`; prueba manual en `docs/lab-s24.md` (paso 9).

