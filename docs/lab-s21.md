# Lab S21: historial de eventos de pedidos

## Línea base HTTP

Medición del 2 de diciembre de 2026 sobre la revisión `928d465`, antes de cambios
de producción. `OrderApiBaselineIT` usa `IntegrationTest`, PostgreSQL 17 y Redis
reales en Testcontainers, un cliente autenticado con JWT de rol CUSTOMER y
20 pedidos PAID con una línea de tres unidades cada uno. WireMock responde con
el nombre del producto. Se ejecuta una petición de calentamiento por endpoint;
se excluyen la preparación, la emisión del token y los trabajos en otros hilos.

| Petición | SQL seguridad/actor | SQL datos | SQL total | Llamadas a catálogo |
|---|---:|---:|---:|---:|
| `GET /api/orders?status=PAID` | 1 | 1 | 2 | 0 |
| `GET /api/orders/{id}` | 1 | 1 | 2 | 1 |

El SQL del actor consulta la asociación en `user_account`. El listado usa una
proyección con joins a clientes y líneas; el detalle carga el pedido con sus
líneas. La captura combina `SqlCapture` para Hibernate y el log de JDBC del
hilo de la petición. Los conteos y sentencias figuran en la salida de Failsafe
`target/failsafe-reports/TEST-com.codeja.master_acdc.ordering.OrderApiBaselineIT.xml`
(busca `S21 baseline` y `S21 ... SQL`); el archivo es generado y se sobrescribe
en ejecuciones posteriores.

Reproducir:

```bash
bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderApiBaselineIT -Dspotbugs.skip -Dpmd.skip
```

## Escritura de eventos

`Order` decide estado, versión y eventos: creación en 1 y un incremento comprobado
por transición. Restaurar carga la versión explícita sin emitir historia. No hay
`@Version` de JPA ni un contador independiente en JDBC.

`OrderEventsAdapter` escribe tipos estables `order.*.v1` y JSONB parametrizado en
`outbox_event`. El historial no tiene consumidor, marcas de procesamiento ni
borrado. Se conserva `order_confirmation_outbox` y su relay; la cancelación sigue
publicándose para liberar stock síncronamente, dentro de la misma transacción.
Estas fronteras conservan los ADR 0012, 0013, 0014 y la deuda aceptada del ADR 0016.

La creación valida antes del lookup por lote de productos. `PrepareOrderService`
captura los nombres disponibles fuera de la transacción de reserva/escritura;
la ausencia de nombres no decide stock ni impide crear. Los snapshots solo viven
en el evento: los GET siguen leyendo nombres actuales. La FK de Identidad impide
crear una cuenta huérfana como fixture real; el escenario de cliente ausente usa
el spy existente del puerto de actor, manteniendo real el lookup de clientes.

`OrderPaymentPhasesService` recarga el agregado en inicio, abandono y confirmación;
cada fase tiene su propia transacción corta, UPDATE condicional por estado,
propietario y versión, y publicación una sola vez. Precios y autorización HTTP
quedan fuera. Cancelación y reembolso también comparan versión: solo el ganador
publica. Un fallo final conserva PAYING y el inicio ya confirmado; un fallo de
abandono no simula que el pedido haya vuelto a PENDING.

Los cuatro comandos devuelven ETag fuerte `"N"` desde la versión del resultado
de aplicación, sin releer el pedido ni añadir campos al JSON. No se incorpora
If-Match. No se han añadido read models, proyectores ni checkpoints.

## Despliegue y vuelta atrás

V12 es expansiva: añade `orders.version` con default 1 y el historial vacío.
Los pedidos anteriores no reciben eventos sintéticos; su primer comando produce
versión 2. Aunque los inserts antiguos sigan funcionando, sus escritores no
versionan ni emiten historia: hay que detener comandos durante la actualización
coordinada de todos los escritores, sin mezclar versiones.

Una vuelta atrás requiere parar escrituras, conservar columna e historial y
decidir la reconciliación antes de reactivar. No se borran eventos ni se revierte
el esquema de forma destructiva.

## Verificación de esta implementación

Ejecuciones del 2 de diciembre de 2026, con Docker disponible:

- 203 casos de integración verdes en 20 suites seleccionadas a lo largo del
  loop (incluyen los 97 casos de `SecurityMatrixIT` y los 29 de caracterización).
  Se consultaron sus informes sin volver a ejecutar los casos ya verdes.
- Los 16 escenarios de la spec tienen su `@DisplayName` exacto y un informe
  Failsafe verde. Historial: 19 casos; atomicidad: 9; concurrencia nueva: 2;
  migración: 2; ETag: 2; frontera transaccional de creación: 1.
- 40 comprobaciones de arquitectura verdes, incluidos `TableOwnershipTest`,
  mapa de contextos, hexágono y autorización, sin cambios de reglas o baselines.
- `OpenApiExportIT`: 2 casos verdes. Se copió el contrato generado; el diff solo
  añade cabeceras ETag y descripciones de las respuestas de comandos.
  Spectral: 0 errores, 20 avisos de descripciones ya ausentes; oasdiff: ningún
  cambio incompatible. `structurizr validate`: correcto.
- La repetición de `OrderApiBaselineIT` tras implementar conserva 2 consultas
  SQL por GET y 0/1 llamadas a catálogo para lista/detalle. No sustituye las
  cifras ni la revisión originales de la línea base.

Antes de que Verify limpie los informes, se guardó una copia local en
`target/s21-evidence/failsafe-reports/` y
`target/s21-evidence/surefire-reports/` (no versionada).

`graphify update .` terminó correctamente: 6496 nodos y 16043 aristas.
Avisó de 19 SQL sin extracción por faltar `tree_sitter_sql`, y de dos JSON
sin nodos (`settings.json`, `skills-lock.json`). No se añadieron dependencias
para ampliar el grafo; estos avisos no equivalen a verificar SQL con el grafo.

`bash ./verify-quality.sh --fast` terminó en verde: 410 tests Surefire y
212 casos Failsafe, sin fallos, errores ni omitidos; un único contexto de
integración. Pasaron specs y trazabilidad, capa 1, SAST/secretos, guardianes y
el gate de ramas de Identidad (mínimo 80 % por paquete, sin modificarlo).
El modo rápido omitió los pipelines de servicios sin cambios y PIT de Precios;
no se ejecutó `--full`. Contrato y Structurizr se comprobaron por separado
como se detalla arriba.

Al reanudar el cierre, `spotless:apply` terminó en verde sin cambiar archivos.
Se comprobaron los informes existentes (410 Surefire y 212 Failsafe verdes),
sin repetir los tests del loop.
