# Design

## Context

Motivación y alcance: `proposal.md`. Decisiones de negocio confirmadas: día UTC del evento de pago, ventas brutas, solo proyección interna y exclusión con incidencia técnica de confirmaciones sin importe.

Evidencias del código:

- `OrderConfirmed` contiene orderId, productIds, aggregateVersion y occurredAt. `OrderEventMapper.confirmed` serializa `order.confirmed.v1` sin importe.
- `OrderPaymentPhasesService.settle` carga el agregado, registra el pago, persiste y publica. `OrderPayments.fixedAmount(orderId, customerId)` ya permite obtener el importe fijado.
- `OrderProjectionEvent` y `OrderProjectionPayloadMapper` no transportan importe. `OrderProjectionProcessorAdapter` valida el envelope, registra fallos de payload y reclama el checkpoint con `FOR UPDATE SKIP LOCKED`.
- `TransactionalOrderProjectionBatch` mantiene el lock PostgreSQL hasta commit; Mongo queda fuera de esa transacción (ADR 0018).
- `OrderSummaryProjector` usa escrituras idempotentes y condición de versión para estado. Esa condición no sirve para ventas brutas: un reembolso v4 no debe descartar una confirmación v3 que llegue después.
- V10 guarda `payment_amount NUMERIC(19,2)`; `PaymentsAdapter` autoriza en COP. Se conserva esa moneda y precisión, sin convertir ni introducir multimoneda.
- V13 crea `projection_checkpoint` y `projection_failure`. Las migraciones publicadas no se editan.
- `OrderSummaryProjectorIT` usa `OrderProjectorSupport extends IntegrationTest` con Mongo real.

Las specs principales de ordering aún describen nombres actuales en GET; el change implementado `serve-order-queries-from-read-models` y el ADR 0018 describen snapshots. Esta propuesta toma ese código y ADR como base técnica sin reescribir ni sincronizar esa discrepancia documental.

## Goals / Non-Goals

**Goals:** resultado determinista, importes decimales exactos, recuperación tras escritura parcial y aislamiento del progreso de las otras vistas.

**Non-Goals:** transacciones distribuidas, nuevo motor genérico de proyecciones, cambiar la política de precios, reparar el historial anterior o añadir rutas HTTP. No se decide ningún hotspot abierto de cancelación, reembolso o precios.

## Decisions

### 1. Importe opcional aditivo, emitido por el agregado

Añadir `@Nullable BigDecimal fixedAmount` al final de `OrderConfirmed`, manteniendo nombres y significado de sus cuatro campos previos y el tipo durable `order.confirmed.v1`. El mapper escribe el campo numérico cuando está presente; ausencia o null siguen siendo compatibles.

`OrderPaymentPhasesService.settle` obtiene el importe mediante el puerto existente dentro de la transacción final y lo entrega a `Order.registerPayment`, que crea el evento. El servicio no construye eventos ni decide estados. Un importe ausente en una confirmación nueva es una inconsistencia: se rechaza antes de mutar el agregado y se revierte la fase final; nunca se vuelve a consultar precios. La opcionalidad admite eventos legados, no nuevos cobros incompletos.

Actualizar todos los consumidores Java de la firma, incluidos `OrderTest`, `OrderPaymentPhasesServiceTest`, `OrderEventMapperTest` y `OrderEventsAdapterTest`; no añadir sobrecargas de compatibilidad. Si una firma protegida resulta afectada, detener implementación para decisión humana.

Alternativas descartadas: leer orders desde el proyector (impide replay autónomo), recalcular precios (cambia el importe) y cambiar el tipo del evento (innecesario para un campo opcional).

### 2. Dos colecciones acotadas por documento, propiedad de ordering

| Colección | Clave | Campos | Acceso e índice |
|---|---|---|---|
| `daily_sales_contributions` | `_id=orderId` | paymentVersion, occurredAt, saleDay UTC, fixedAmount decimal | Inserción idempotente por id; agregado por saleDay, índice `{saleDay:1}` |
| `daily_sales` | `_id=YYYY-MM-DD` UTC | paidOrderCount entero largo, totalAmount decimal | Una fila por día con ventas; índice `_id_` |

Los documentos son package-private y sus mappers dedicados hacen la conversión. Persistir importes como Decimal128, nunca double ni texto sumable; validar el dominio decimal de NUMERIC(19,2) sin redondear el evento. Cero es válido y cuenta un pedido; negativos, valores no numéricos o fuera de representación producen diagnóstico de importe inválido.

No almacenar arrays de todos los ids en el documento diario: crecerían sin límite. No usar `$inc`, `$push`, `save` ni reemplazo de documentos. Una contribución inmutable por pedido evita multiplicar ventas por versiones posteriores; la máquina actual admite una sola confirmación por pedido.

### 3. Recalcular el día después de toda entrega válida

`DailySalesProjector`, conectado por un puerto en `ordering.application.port`, recibe datos de aplicación, nunca `OrderConfirmed` ni el agregado.

1. Para una confirmación válida, derivar saleDay de occurredAt en UTC.
2. Insertar la contribución con upsert y `$setOnInsert` por orderId. Un duplicado no modifica el importe ni la fecha originales.
3. Agregar contribuciones del día con count y sum decimales mediante clase de documento tipada.
4. Actualizar juntos paidOrderCount y totalAmount mediante `$set`/upsert por día.
5. Solo al terminar correctamente puede avanzar el checkpoint.

La agregación se repite incluso si la contribución ya existía. Así, un fallo entre pasos 2 y 4 deja un trabajo reparable al repetir; un fallo de commit PostgreSQL después del paso 4 también es idempotente. Se ignoran las transiciones no confirmadas y no se mantiene un máximo de versión de estado que pueda ocultar una confirmación antigua.

La serialización es parte del contrato operacional: todas las instancias que escriban estas colecciones usan el mismo nombre de checkpoint `daily-sales`. El lock existente evita que un cálculo antiguo sobrescriba uno más nuevo. No se permite otro consumidor con nombre distinto sobre las mismas colecciones; una reconstrucción exige pausa y drenaje.

Alternativas descartadas: contador incremental más marca separada (ventana de doble conteo o pérdida), transacciones Mongo nuevas (infraestructura adicional) y deduplicación en memoria (no sobrevive a reinicios).

### 4. Consumo e incidencias técnicas

Reutilizar el consumo de `OrderProjectionProcessorAdapter` y el batch transaccional; añadir runner `DailySalesProjectionRunner` y cableado en una configuración dedicada. Mantener lote, elegibilidad, pausa y frecuencia del patrón actual.

Extender el contrato de aplicación y mapeo para transportar el importe opcional. La validación específica de ventas se ejecuta antes de llamar al proyector: ausencia/null produce `missing-confirmed-amount`, importe presente inválido produce `invalid-confirmed-amount`. Esa validación es propia de daily-sales; resumen y detalle no pasan a exigir el campo nuevo. Separar esta validación de las llamadas Mongo, sin capturar fallos de almacenamiento como payload corrupto.

Registrar códigos cerrados mediante `projection_failure`, clave `(event_id, projection_name)`, con `Clock` inyectado. No registrar payload, mensajes de excepciones ni datos personales. Incidencia y avance se confirman juntos; un fallo al registrar revierte el progreso. La ausencia de importe es una incidencia técnica de proyección, no un nuevo caso del contexto Atención al cliente.

Se conserva el tipo del envelope y sus validaciones actuales. No inferir ventas por status PAID de un imported ni consultar tablas operativas. Los otros eventos avanzan sin efecto sobre ventas. Si ampliar el procesador requiere agrupar parámetros, usar un record pequeño; no crear un framework ni constructores de compatibilidad.

### 5. Tests primero

Antes de implementar el proyector, escribir `DailySalesProjectorIT extends IntegrationTest`: suma exacta, medianoche UTC, cero, duplicados, confirmed v3 → started v2 → placed v1 y refunded v4 → confirmed v3. Instanciar el adaptador bajo prueba con Mongo real cuando baste; no crear contexto ni contenedores propios.

Probar el runner con PostgreSQL y Mongo reales: escritura parcial, rollback de checkpoint, ausencia de importe, fallo al registrar incidencia, coordinación entre instancias, pausa y replay. Para la escritura parcial preparar una contribución real sin resumen y volver a entregar el evento; para fallos reales de Mongo usar un destino de prueba inválido o indisponibilidad controlada en la frontera, sin mocks de consultas.

Las suites nuevas limpian sus colecciones tras pausar y drenar, sin alterar la base compartida protegida. Los escenarios llevan `@DisplayName` exacto y nombres `should_<comportamiento>_when_<condición>`.

## Reglas de arquitectura

- ADR 0013: daily-sales pertenece a Pedidos; no añade contexto ni amplía el shared kernel.
- ADR 0014: no introduce consultas ni efectos entre contextos; ningún módulo accede a sus colecciones. No se consulta persistencia ajena.
- ADR 0018: puertos de consulta/proyección en `ordering.application.port`; dominio libre de Spring/Jackson/Mongo; aplicación sin dependencias de infraestructura.
- `readmodel` depende de contratos de aplicación y solo de los tipos de dominio ya permitidos; BigDecimal, Instant y LocalDate son Java. No depende de eventos, agregados, domain.port ni clientes HTTP.
- Config conecta adaptadores mediante puertos y abre transacciones con `TransactionTemplate`; los adaptadores no dependen unos de otros.
- Comprobaciones existentes: `OrderingReadModelArchitectureTest`, `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `ContextMapTest` y `TableOwnershipTest`. No modificar guardianes ni baselines para permitir la implementación.
- Antes de implementar, revisión humana del inventario de colecciones de `docs/domain/context-map.md` y de la extensión del ADR 0018, ambos protegidos. Esta propuesta documenta las nuevas colecciones; no autoriza editar esos archivos.
- Actualizar mínimamente la relación Pedidos → Mongo en `workspace.dsl` para mencionar ventas, citando `DailySalesProjector.java`; conservar claves y estructura de vistas. Diagramas solo por export.

## Risks / Trade-offs

- Recalcular un día cuesta O(n) por confirmación y O(n²) acumulado por día → índice saleDay, agregación en Mongo y aceptación explícita del coste para este lab; medir antes de adoptar otro diseño para alto volumen.
- Escrituras Mongo y checkpoint no son atómicos → idempotencia y recálculo obligatorio, pruebas de las dos ventanas de fallo. La vista puede quedar temporalmente retrasada.
- BIGSERIAL no ordena commits → se hereda la limitación de commits tardíos documentada en ADR 0018; no prometer entrega sin pérdidas arbitrarias.
- Confirmaciones anteriores sin importe → diagnóstico visible y totales parciales del historial por decisión del usuario; no backfill.
- Writers de versiones anteriores pueden seguir emitiendo sin importe → despliegue coordinado y visibilidad de incidencias; no presentar el total como histórico completo.
- Cambios del DTO de proyección compartido → regresión de ambos proyectores y del parser con eventos legados, además de los nuevos tests.

## Migration Plan

1. Revisar propuesta y documentación protegida con una persona. Ejecutar caracterización de API antes de cambiar firmas o refactorizar código conectado.
2. Añadir V14 (o siguiente versión libre) que inserta únicamente el checkpoint `daily-sales` a 0. No crear tablas ni modificar V10–V13. Test de migración con checkpoints existentes e invariantes en `db/checks/`.
3. Inicializar colecciones e índice mediante adaptador explícito; usar la configuración existente de Mongo ordering. Cablear el nuevo runner con los defaults del patrón actual, sin editar application.yaml.
4. Desplegar productores con fixedAmount y consumidor. Reproducir desde 0: confirmar que los eventos antiguos sin importe generan incidencias y no ventas. No modificar el historial.
5. Reconstrucción: pausar y drenar, guardar horizonte y resultado, vaciar solo ambas colecciones daily-sales, reiniciar solo su checkpoint y reproducir hasta el mismo horizonte. Conservar incidencias existentes: su clave evita duplicarlas. Comparar totales; no repetir efectos de stock.
6. Rollback: parar el nuevo consumidor y volver al binario previo conservando checkpoint, colecciones e historial. Los consumidores antiguos ignoran el campo opcional. Una vuelta futura a esta versión reconstruye desde eventos; los pagos emitidos sin importe durante rollback quedan diagnosticados.
