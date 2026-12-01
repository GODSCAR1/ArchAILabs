# Design

## Context

Motivación y alcance: `proposal.md`. Evidencias leídas durante la planificación:

- `CatalogOrderAmountCalculator.calculate` agrupa cualquier `RestClientException` en `CatalogUnavailableException` y lanza `PaymentPriceUnavailableException` cuando falta una línea. Existe `CatalogOrderAmountCalculatorTest` con cálculo y producto omitido; no existe su IT HTTP.
- `CatalogInternalController` devuelve la lista que obtiene `CatalogPricesMongoAdapter`: los identificadores inexistentes se omiten en HTTP 200, no provocan actualmente 404. `product-not-found` es un type existente del servicio; la traducción de ese 404 será defensiva, no un cambio del proveedor.
- El grupo `catalog` usa `CatalogClient`, reenvía bearer de usuario y tiene lectura de 2 s en `src/main/resources/application.properties`. No hace falta editar esa configuración protegida.
- `PaymentsAdapterIT` ya comprueba HTTP 200, 402/409 con types conocidos y contenido privado, 5xx, conexión reiniciada, timeout y respuesta sin estado. `PaymentsHttpInterceptor` permite únicamente los types `payment-declined` e `idempotency-conflict` en logs; el puerto devuelve el enum `PaymentResult`.
- `ConfirmationConfiguration` no abre una transacción exterior. `ConfirmOrderService` obtiene precios después de `fixedAmount` y antes de `startAttempt`; autoriza después de esta última operación. `OrderPaymentJdbcAdapter` encapsula sus operaciones transaccionales.
- `OrderConfirmationRelay` lee en una transacción, publica después y marca procesado en otra. `OutboxRelayIdempotencyIT` ya verifica ausencia de transacción al publicar en su caso concurrente.
- `StockReconciliationJob` consulta lotes y publica sin envoltura transaccional. `StockProjectionAdapter` consulta disponibilidad antes de llamar a `CatalogStockClient`; `StockProjectionConfiguration` tampoco añade transacción. Esta es evidencia estática del límite transaccional de reconciliación, no una verificación automática; no se añade un IT de ese límite.
- En `CheckoutPaymentIT` se observó que un fallo HTTP de publicación del relay llega al manejador de tareas programadas con el cuerpo remoto en el mensaje de la excepción. La decisión humana incorpora su corrección y la del mismo riesgo en reconciliación a este change.
- `docker/verify-compose.sh` ya crea fixtures, autentica por gateway, confirma y observa convergencia. No prueba caídas. El stack y las variables disponibles son información de la persona, no una comprobación realizada en esta fase.
- `CatalogProduct` ya incluye `rating` y `latestReviews`; `CatalogProductMongoMapper` construye la ficha desde esos campos.

## Goals / Non-Goals

**Goals:** cerrar la clasificación de errores y dejar pruebas que fallen ante regresiones de traducción, timeout o límite transaccional; comprobar caída y recuperación sin introducir otra infraestructura de tests.

**Non-Goals:** modificar los servicios proveedores, OpenAPI del paso 7, infraestructura común, tipos de pago o política comercial. No se resuelven H1, H4 ni H8: se conserva la regla actual de fijar el importe en el primer intento y reutilizarlo.

## Decisions

### 1. Clasificación en el adaptador consumidor de catálogo

Capturar primero el fallo con respuesta HTTP, leer solo el `type` del ProblemDetail y después clasificar errores de transporte. No comparar textos de `detail`. El parseo ilegible de un 4xx no lo convierte en indisponibilidad. Mantener el cálculo de precios existente y reutilizar los mappers dedicados si se necesita transformar el problema remoto.

| Respuesta de catálogo | Resultado del adaptador | Confirmación pública |
|---|---|---|
| 200, todos los productos | Importe con reglas existentes | 200 PAID si autoriza pagos |
| 200, producto omitido | `PaymentPriceUnavailableException` | 422 `payment-price-unavailable` |
| 404, type exacto `https://api.master-acdc.dev/problems/product-not-found` | `PaymentPriceUnavailableException` | 422 `payment-price-unavailable` |
| Otro 4xx, también 404 sin type conocido | Nueva `CatalogCallFailedException` | 500 `catalog-call-failed`, sin `Retry-After` |
| 5xx | `CatalogUnavailableException` | 503 `catalog-unavailable`, `Retry-After: 1` |
| Retraso 3 s, cortado por lectura 2 s | `CatalogUnavailableException` | Igual 503, tiempo medido < 2,5 s |
| Conexión reiniciada | `CatalogUnavailableException` | Igual 503 |

Los types públicos de la tabla llevan el prefijo `https://api.master-acdc.dev/problems/`.

Conservar `PaymentPriceUnavailableException` y su traducción pública 422 `payment-price-unavailable`: en este contrato es el «UnknownProduct» de la tabla del lab, tanto para producto omitido en 200 como para el 404 conocido. No renombrar excepción ni type para coincidir con el vocabulario del enunciado. `UnknownProductException` y 422 `unknown-product` siguen limitados al caso existente de creación con producto desconocido en Inventario.

**Compatibilidad por decisión humana:** `OrderApiCharacterizationIT` fija el type `payment-price-unavailable`; se conservan ese guardián, el escenario «Falta precio de un producto», los tests existentes y la fila del ADR 0017 §3. La propuesta anterior de cambiar a `unknown-product` queda descartada: solo era un renombre para coincidir con el lab. `docs/lab-s23.md` explicará la equivalencia de nombres sin anunciar una ruptura de contrato para producto ausente. El cambio observable que permanece es 4xx inesperado → 500 `catalog-call-failed`, sin `Retry-After`.

Para el 500 nuevo, registrar ERROR con operación y estado HTTP; solo incluir un type si pertenece a una lista cerrada. No registrar la excepción HTTP completa, su mensaje, `detail`, URL con parámetros, cuerpos, cabeceras, JWT ni datos personales. No añadir reintentos o circuit breakers. Otros fallos técnicos de decodificación mantienen el tratamiento existente salvo los casos expresamente especificados.

Para los fallos HTTP de publicación de stock del relay de confirmaciones y de `StockReconciliationJob`, registrar solo el estado HTTP y el `type` del ProblemDetail si existe; nunca registrar el cuerpo ni el mensaje de `RestClientResponseException`. Corregir en el adaptador o en el punto que captura el error, preservando la recuperación y sin desactivar logs ni cambiar el manejador global de tareas programadas para ocultarlo. Un test Java no guardián con WireMock y `CapturedOutput` verifica ambos caminos ante 4xx y 5xx, con un marcador sintético en el cuerpo ausente del log y con estado y `type` presentes.

Alternativa descartada: conservar 503 para todos los errores; oculta errores propios y anima a reintentar. Tampoco se clasifica cualquier 404 como producto desconocido: podría ser una ruta equivocada.

### 2. Pagos: motivo interno, contrato intacto

Decisión humana: la fila «402/409 → declined con el motivo» se cumple con el estado HTTP y el type permitido que `PaymentsHttpInterceptor` ya conserva para diagnóstico y registra de forma segura. El conjunto cerrado actual basta; para type ausente, desconocido o ilegible el log conserva solo el estado. No se almacena ni se arrastra el texto remoto.

No modificar `PaymentResult`, `PaymentGateway`, `PaymentsAdapterIT`, la API ni la persistencia. Ejecutar el guardián existente y documentar sus casos y resultado real. No duplicar sus pruebas de reset ni 402/409.

Exponer motivos cambiaría el contrato y podría revelar reglas antifraude; merecería su propio change y su ADR, además de revisión de seguridad. No hace falta migración. Alternativas descartadas: enum con estado mutable, sobrecarga de compatibilidad, campo público adicional o persistencia de motivos.

### 3. IT HTTP de catálogo y límites transaccionales

Crear `CatalogOrderAmountCalculatorIT` extendiendo `IntegrationTest` sin anotaciones de configuración, imports, perfiles, propiedades, mocks o contenedores propios. Inyectar el calculador real y usar el WireMock compartido. Autenticar con emisor y decodificador reales, como `PaymentsAdapterIT`; limpiar el contexto de seguridad al terminar.

Conservar `CatalogOrderAmountCalculatorTest` con sus expectativas actuales de cálculo y producto omitido. El IT cubre cada fila de la tabla, parámetros/bearer, 400/401/403/409/422/429 representativos, 404 conocido/desconocido/sin type/ilegible y variación de `detail`. Para logs, marcadores privados sintéticos prueban ausencia de filtraciones. Medir con `System.nanoTime` solo la invocación (sin preparar fixtures, JWT ni stubs); exigir < 2500 ms ante demora de 3000 ms, sin elevar el límite si falla.

Añadir o ampliar tests de checkout no protegidos para verificar status/type, `Retry-After` presente o ausente, PENDING persistido, contador e importe intactos, stock y cero autorizaciones ante fallo de precios.

La aserción de ausencia de transacción debe ejecutarse **en el hilo llamante, justo antes de delegar al cliente HTTP real**, con `TransactionSynchronizationManager.isActualTransactionActive()`. WireMock remoto por sí solo no puede observar el hilo de Pedidos.

Sin cambiar el contexto compartido, añadir únicamente un IT de límites transaccionales de confirmación. Usar `ConfirmationConfiguration.confirmOrderUseCase` y el montaje real del calculador, con dependencias reales inyectadas y delegados locales de `CatalogClient` y `PaymentGateway`; comprobar tanto el primer cálculo como la autorización tras `startAttempt`.

Los delegados no simulan respuestas ni consultas: delegan a HTTP real contra WireMock y a PostgreSQL real. Esto permite detectar una transacción añadida al camino de confirmación sin añadir spies al contexto. Verificar que las aserciones se alcanzaron, además del resultado observable. No basta con comprobar que el hilo del test está fuera de transacción antes o después de la llamada.

Para relay, ejecutar `OutboxRelayIdempotencyIT` intacto: su escenario concurrente ya comprueba `isActualTransactionActive()` al publicar; no duplicar ese caso. Para reconciliación, documentar en `docs/lab-s23.md` la evidencia estática de `StockReconciliationJob`, `StockProjectionAdapter` y `StockProjectionConfiguration` descrita en Context; no añadir un IT del límite transaccional del job ni presentar esa inspección como cobertura automática. El test no guardián de registro seguro cubre los fallos HTTP de ambos caminos, no su límite transaccional. La aceptación Compose conserva la comprobación operativa de caída y recuperación.

Cada escenario que permanece en el delta tiene un test Java ejecutado por Verify con su `@DisplayName` exacto. Los guardianes conservan sus nombres: sus pruebas y Compose son evidencia complementaria, no trazas sustitutivas. Para pagos, ampliar tests no guardianes con los nombres exactos sin modificar `PaymentsAdapterIT`. Para la recuperación de confirmación, el IT de pedidos usa WireMock con precios 503 y luego 200 y comprueba PAID, una sola reserva y una autorización; Compose complementa la prueba con gateway, continuidad de Pedidos y convergencia de proyección.

Si se detecta una violación transaccional, separar lectura, HTTP y escritura en el montaje permitido, preservando atomicidad local, propiedad e idempotencia. La corrección acotada del registro HTTP indicada arriba sí entra en el alcance. No mover transacciones a dominio o aplicación. Si el arreglo requiere infraestructura protegida, nueva frontera o cambiar firma de un guardián, detenerse y pedir permiso; no añadir compatibilidad para esquivarlo.

### 4. Aceptación Compose recuperable

Crear `docker/verify-sync-call-failures.sh`, siguiendo el patrón Bash + Python con asserts del script existente. No modificar el smoke test ni arrancar/reconstruir todo el stack automáticamente: precondición de stack levantado con imágenes correspondientes al código verificado.

Usar `COMPOSE_DISABLE_ENV_FILE=1` en todo comando Compose; no leer `.env` ni imprimir configuración resuelta o secretos. Generar fixtures sintéticos y credenciales aleatorias como el smoke existente, retirar el rol temporal y limitar SQL a preparar/verificar datos del laboratorio con parámetros, nunca para implementar comunicación entre servicios.

Secuencia:

1. Comprobar precondiciones de servicios saludables y preparar producto, stock y cuenta; crear y confirmar un pedido de control para generar una confirmación recuperable si procede.
2. Instalar `trap`/`finally` **antes** de parar catálogo. Ejecutar `docker compose stop catalog-service` sin tocar volúmenes ni otros servicios.
3. Crear un pedido nuevo sin importe fijado por gateway: HTTP 201. Confirmarlo: HTTP 503, `Retry-After: 1`, type de **Pedidos** `catalog-unavailable`; GET detalle y GET listado PENDING: HTTP 200.
4. Observar al menos una pasada fallida del job con plazo acotado basado en su intervalo efectivo (por defecto un minuto), mediante logs filtrados sin volcar cuerpos ni credenciales. Correlacionar con la ventana temporal de la parada. No dar por probado el job solo porque un GET funciona. Volver a crear/consultar, comprobar ordering saludable y que no ha cambiado su identificador ni contador de reinicios. Esta evidencia operativa no demuestra por sí sola el límite transaccional, que para reconciliación se documenta por inspección de código.
5. Arrancar únicamente catálogo y esperar su health con plazo acotado. Reintentar la confirmación: HTTP 200 PAID, sin segunda reserva, una autorización efectiva para la clave; observar convergencia de stock y una publicación posterior a la recuperación. Distinguir la recuperación del job de la del relay mediante la proyección de un producto de control sin evento de confirmación pendiente, observada dentro del plazo del job; no añadir un IT del límite transaccional de reconciliación.
6. Restaurar siempre catálogo y comprobar su salud incluso si falla una aserción, conservando el error original y mostrando aparte si falla la restauración. No borrar datos ni volúmenes; declarar los fixtures persistentes de laboratorio.

La diferencia con el enunciado se documentará: POST `/api/orders` no necesita catálogo; el 503 corresponde a POST `/api/orders/{id}/confirmation`. Sin nuevo endpoint ni cambios de gateway.

Documentar en `docs/lab-s23.md` como aceptación de Compose, no como escenarios del delta ni como prueba del límite transaccional: la reconciliación fallida no interrumpe pedidos y una pasada posterior publica el stock actual tras recuperar catálogo. La ausencia de transacción en el relay se documenta por el guardián existente; la de reconciliación, solo por inspección estática.

### 5. Reseñas: documentar, no implementar fallback

En `docs/lab-s23.md` explicar que resumen de valoración y reseñas recientes ya están en el mismo documento Mongo de catálogo; no hay una llamada síncrona a reseñas que proteger. La fila de fallback de reseñas del ADR 0017 es una expectativa del enunciado que no corresponde a esta implementación. No editar el ADR. La degradación aplicable será la del paso 8 (`productName: null`, `catalogAvailable: false`), fuera de este change.

### Reglas de arquitectura

Según ADR 0013 y ADR 0014, con la separación y excepciones explícitas del ADR 0017:

- `ordering.infrastructure` usa `inventory.api` para reserva/proyección, nunca persistencia de Inventario; el nuevo error de catálogo pertenece a Pedidos.
- `ordering.infrastructure.adapters.out.catalog` usa solo el shared kernel de `pricing.domain.model`; no introduce imports Java de `catalog-service`.
- Inventario consulta su stock y publica por su cliente HTTP; no depende de Pedidos ni de la persistencia de Catálogo. Identidad conserva las implementaciones existentes de los open host services.
- Dominio y aplicación siguen libres de HTTP/Spring; adaptadores entrantes usan casos de uso y la traducción web, no puertos salientes.
- ArchUnit comprobará `modules_are_free_of_cycles`, `modules_only_use_the_published_api_of_other_modules`, `cross_context_calls_only_use_catalogued_ports`, `no_module_touches_another_modules_persistence`, `shared_kernel_is_limited` y las reglas hexagonales existentes, sin editar reglas ni bases congeladas.
- No hay nuevas relaciones, contenedores ni componentes entre módulos en `workspace.dsl`; sus flujos actuales ya muestran lectura, HTTP y posterior escritura. No necesita actualización estructural.

## Risks / Trade-offs

- [Confusión entre UnknownProduct del lab y el contrato público] → documentar la equivalencia con `payment-price-unavailable`, conservar el type 422 y ejecutar `OrderApiCharacterizationIT` sin modificarlo.
- [Variación de tiempo en CI] → medir solo llamada, reutilizar contexto y autenticar antes; investigar cualquier > 2,5 s, no subir el umbral.
- [El transporte puede repetir un GET ante reset] → no añadir reintentos de aplicación ni exigir un número de GET que contradiga el transporte; sí mantener la ausencia de reintento de autorización y no iniciar pagos al fallar precios.
- [Reconciliación sin nuevo IT transaccional] → identificar expresamente la evidencia estática y su límite; comprobar continuidad y recuperación operativas en Compose sin atribuirles una aserción del estado transaccional.
- [Datos y parada en Compose] → fixtures únicos, plazos limitados y restauración garantizada; ejecutar en el laboratorio autorizado, no en producción ni concurrentemente con otras pruebas del stack.
- [Pruebas montadas desde factorías] → invocar las factorías y clientes de producción, no una copia del flujo; complementar con checkout y Compose del bean desplegado.

## Migration Plan

No hay migración de datos ni cambio de pagos. Tras revisión humana de estos artefactos y petición explícita de apply, implementar y ejecutar unitarios, los IT afectados secuencialmente, validación del delta y Verify fast. Empaquetar/reconstruir ordering mediante el flujo existente y ejecutar la aceptación Compose; registrar resultados reales en el lab.

Un rollback despliega la imagen anterior de ordering: revierte también la traducción a los errores anteriores sin tocar datos. Catálogo debe quedar arrancado independientemente del resultado de la aceptación. No sincronizar ni archivar specs; eso corresponde a una persona.
