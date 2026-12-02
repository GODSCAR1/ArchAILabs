# Tasks

Todas las casillas corresponden a implementación futura, tras revisión humana y `/opsx-apply`. Cada escenario usa `@DisplayName` con su nombre exacto en `specs/daily-sales/spec.md`. Los IT heredan `IntegrationTest`, sin configuración ni contenedores propios, y se ejecutan secuencialmente.

## 1. Revisión y tests del proyector primero

- [x] 1.1 Obtener revisión humana del diseño y del inventario de colecciones en el mapa de contextos y ADR 0018 protegidos; conservar las fronteras. Verificación: revisión documentada y tests existentes `OrderingReadModelArchitectureTest`, `ContextMapTest` y `TableOwnershipTest`, sin modificar reglas.
- [x] 1.2 Ejecutar y conservar la línea base `OrderApiCharacterizationIT` antes de modificar firmas o refactorizar el procesador; comprobar respuestas estrictas sin cambiar sus aserciones.
- [x] 1.3 Escribir primero `DailySalesProjectorIT` con «Dos pedidos del mismo día suman sus ventas», «Medianoche UTC separa las ventas», «Confirmación duplicada cuenta una sola venta», «Confirmación y eventos antiguos llegan fuera de orden» y «Reembolso llega antes de la confirmación». Añadir cero y precisión decimal como casos límite. Verificación: ejecutar y registrar el fallo esperado por funcionalidad ausente antes del código del proyector.
- [x] 1.4 Añadir al mismo IT «Cancelación y reembolso no restan ventas» y «Eventos sin confirmación no crean ventas», con limpieza de colecciones nuevas y pausa/drenaje existentes. Verificación: casos ejecutados inicialmente en rojo por comportamiento ausente; no introducir contexto alternativo ni modificar la base protegida.

## 2. Contrato de confirmación y transporte del importe

- [x] 2.1 Añadir tests en `OrderTest` y `OrderPaymentPhasesServiceTest` para «Confirmación conserva el importe fijado», incluyendo reintento con precio cambiado y ausencia inesperada de importe antes de mutar el pedido. Implementar el campo opcional en `OrderConfirmed` y la entrega del importe fijado al agregado. Verificación: ambos unitarios verdes, sin eventos construidos fuera del dominio.
- [x] 2.2 Actualizar `OrderEventMapper` y todos los callers/fixtures de las firmas modificadas. Añadir tests en `OrderEventMapperTest` y `OrderEventsAdapterTest` para los campos previos intactos, fixedAmount numérico opcional y ausencia/null. Verificación: esos unitarios verdes y compilación sin sobrecargas de compatibilidad.
- [x] 2.3 Extender datos de aplicación y mapeo para el importe opcional, conservando consumo legado de otras vistas. Verificación: `OrderProjectionPayloadMapperTest`, `OrderSummaryProjectorIT`, `OrderDetailProjectorIT` y pruebas del relay, trazadas con «Consumidores anteriores admiten importe opcional»; si se refactoriza el procesador, sus pruebas existentes siguen verdes.
- [x] 2.4 Documentar en `docs/lab-s21.md` el campo opcional, COP y la exclusión histórica; verificar el contrato de evento con `OrderEventMapperTest` y la atomicidad final con el IT existente de eventos de pedidos, sin modificar sus garantías.

## 3. Proyección idempotente y almacenamiento

- [x] 3.1 Implementar puerto de aplicación, documentos package-private y mapper dedicado con tests `DailySalesMongoMapperTest`; representar decimales exactamente y derivar fecha UTC. Verificación: unitarios de mapper verdes y reglas existentes de arquitectura.
- [x] 3.2 Implementar `DailySalesProjector` con contribución por pedido mediante `$setOnInsert`, agregación tipada por día y actualización conjunta de contador/total mediante `$set`. Recalcular también al repetir contribución. Verificación: todos los casos escritos en 1.3 y 1.4 de `DailySalesProjectorIT` pasan.
- [x] 3.3 Inicializar las dos colecciones y el índice saleDay explícitamente; documentar claves, índice y coste de recálculo en `docs/lab-s21.md`. Verificación: `DailySalesIndexesIT` comprueba índices y plan del filtro diario con datos reales; `DailySalesProjectorIT` verifica suma exacta sin arrays crecientes.
- [x] 3.4 Añadir migración siguiente a V13 para el checkpoint daily-sales a 0 e invariante en `src/main/resources/db/checks/`, sin alterar checkpoints existentes. Verificación: `DailySalesCheckpointMigrationIT` con base aislada en PostgreSQL compartido migra desde V13 y comprueba conservación de datos, outbox y progreso previo.

## 4. Runner, incidencias y recuperación

- [x] 4.1 Escribir primero `DailySalesProjectionRunnerIT` para «Confirmación histórica sin importe registra incidencia» e «Importe inválido no altera ventas»; implementar validación específica y códigos saneados antes de escribir Mongo. Verificación: casos verdes para ausencia, null, negativos, formato inválido y límites de precisión, sin modificar pedidos ni stock.
- [x] 4.2 Cablear procesador, batch transaccional y `DailySalesProjectionRunner` con checkpoint único daily-sales, pausa y lock hasta commit. Verificación: `DailySalesProjectionRunnerIT` demuestra consumo real y «Dos consumidores coordinados conservan todas las ventas», además de aislamiento del progreso de resumen y detalle.
- [x] 4.3 Añadir y hacer pasar en `DailySalesProjectionRunnerIT` «Reintento repara una escritura parcial», «Fallo de progreso repite sin duplicar» y «Fallo al registrar incidencia impide avanzar». Comprobar Mongo y PostgreSQL reales, rollback del progreso y ausencia de clasificación incorrecta de errores de almacenamiento.
- [x] 4.4 Añadir `DailySalesRebuildIT` para «Pausa y reconstrucción conservan el resultado»; documentar el procedimiento reproducido de pausa, drenaje, replay, comparación y rollback en `docs/lab-s21.md`. Verificación: IT verde sin leer tablas operativas ni alterar historial, stock o checkpoints ajenos.
- [x] 4.5 Actualizar mínimamente `docs/architecture/workspace.dsl` y exportar diagramas si corresponde, citando el nuevo proyector en la relación Pedidos → Mongo. Verificación: validación Structurizr y tests existentes `OrderingReadModelArchitectureTest`, `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `ContextMapTest` y `TableOwnershipTest`.

## 5. Verificación integrada

- [x] 5.1 Ejecutar todos los IT nuevos o modificados con `bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=<clases> -Dspotbugs.skip -Dpmd.skip`, sin suites paralelas. Verificación: informes verdes de proyectores, runner, reconstrucción, índices y migración; repetir `OrderApiCharacterizationIT` y comprobar que la API conserva su línea base.
- [x] 5.2 Ejecutar Spotless y `graphify update .` tras cambiar código, validar el change con `openspec validate add-daily-sales-read-model --type change --strict` y cerrar con `bash ./verify-quality.sh --fast`. Verificación: unitarios, suites rápidas, arquitectura y gates verdes; documentar límites de Verify rápido y los resultados de IT explícitos, sin atribuirles cobertura no ejecutada.
