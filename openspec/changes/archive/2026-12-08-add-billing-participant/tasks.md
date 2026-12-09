# Tasks

Plan pendiente de revisión; no hay implementación realizada. Cada escenario se prueba con su
`@DisplayName` exacto según `test-plan.md`. Tests e IT solo por `scripts/remote-run.sh`;
prohibidos supresiones, reflexión sobre privados, Thread.sleep y contextos de integración propios.

## 1. Prerrequisitos PERSONA y contratos

- [x] 1.1 PERSONA revisa y publica ADR 0022 y bloques de context-map, incluida propiedad exclusiva de las tablas; confirma excepción de consumo solo para progreso v2 en Catálogo. Verificar con revisión de `person/README.md`, `CheckoutMessagingContractDocumentationTest` y, tras añadir tablas, `TableOwnershipTest`; no tocar nuevas reglas del harness.
- [x] 1.2 PERSONA publica los seis archivos de `person/contracts/` sin modificar contratos v1, y se copian los ejemplos v2 canónicos a los recursos de raíz/Catálogo. Verificar con nuevos `BillingMessagingContractTest`/`CheckoutProgressV2ContractTest` y regresión `CheckoutMessagingContractTest`/`CheckoutProgressContractTest`; cubrir esquemas/ejemplos ausentes, bordes monetarios y campos adicionales.

## 2. Dominio y aplicación de Facturación

- [x] 2.1 Leer/crear package-info y escribir primero `InvoiceTest` para emisión, repetición compatible, identidad incompatible, issuedAt original, restore sin eventos y pullEvents inmutable; después implementar el agregado/records/evento puro. Verificar rojo→verde de esos tests con los DisplayName de billing-checkout, sin tocar CheckoutSaga.
- [x] 2.2 Añadir puertos de negocio, caso de uso y `IssueInvoiceService`; escribir antes `IssueInvoiceServiceTest` de primera emisión, duplicado, contradicción y fallo de publicación. Verificar que publica solo eventos del agregado y devuelve resultado de aplicación; documentar simulación no fiscal en los paquetes.

## 3. Persistencia y soporte común

- [x] 3.1 PERSONA registra solo `billing_invoice`/`billing_checkout_outbox` en OWNER de `TableOwnershipTest`, sin cambiar aserciones. Añadir migración nueva de tablas Billing (V20 si sigue libre), adaptadores y mappers, sin tocar V19, políticas ni tablas de Pedidos. Verificar con `InvoicePersistenceMapperTest`, `BillingPersistenceIT`, `SchemaIT` y `TableOwnershipTest`, incluyendo ausencia de FK o consultas intercontextos.
- [x] 3.2 PERSONA aplica los cambios de limpieza/drenado comunes de `person/integration-support.md` cuando los beans Billing existan; sin TestcontainersConfiguration, contexto o contenedores nuevos. Verificar `IntegrationTestInfrastructureIT` y dos ejecuciones consecutivas de `BillingPersistenceIT`, con aislamiento entre métodos.
- [x] 3.3 Implementar exclusión por sagaId ausente/presente y transacción única de factura/respuesta con TransactionTemplate en config. Verificar `BillingAtomicityIT`, `BillingConcurrencyIT` y `BillingIdempotencyIT`: rollback al fallar outbox, carrera de creación, duplicado con distinto eventId y recarga con reloj avanzado.

## 4. Frontera Kafka del participante

- [x] 4.1 Añadir mensaje/mapper/listener propios y wiring Billing: validación contractual estricta, clave sagaId, solo IssueInvoice y resultado InvoiceIssued. Verificar `BillingCommandMapperTest` y `BillingParticipantIT`, incluidas anomalías sin respuesta de negocio; actualizar docs/events y glosario sin atribuir activación a la SAGA.
- [x] 4.2 Declarar canal/DLT y política íntegra de fallos de Billing sin importar adaptadores ajenos. Verificar `BillingKafkaConfigurationTest`, `BillingFailureHandlingTest` y `BillingDeadLettersIT`: retención/grupo, veneno, infraestructura, inesperadas intercaladas y ACK del DLT antes del offset; documentar la topología activa del participante.
- [x] 4.3 Añadir relay/scheduler del outbox Billing con SKIP LOCKED, orden por saga y ACK/marcado transaccional. Verificar `BillingRelayIT`: relays concurrentes, fallo de envío, fallo tras ACK y recreación contra pendientes; mismo mensaje al reenviar y una sola factura.
- [x] 4.4 Probar que instalar Billing no cambia el checkout actual con `BillingCheckoutIsolationIT` y regresión `CheckoutCompletedIT`: COMPLETED/PAID previo, ningún IssueInvoice/factura y productor de progreso solo v1. Actualizar workspace.dsl con componente/relaciones justificadas y docs/lab-s22 con evidencia real, no con el flujo futuro como si estuviera activo.

## 5. Lectores de progreso v1/v2 sin productor v2

- [x] 5.1 Añadir primero casos v2 a `OrderSupportEventMapperTest` y `OrderProjectionEventMapperTest`; implementar discriminación por tipo/versión y validación v1/v2, ajustando `OrderSupportProjectionEvent.Snapshot` y sus callers sin importar dominio de CheckoutSaga. Verificar espera/aviso/emisión, retries cinco/máximo, compensaciones limitadas y v1 intacto; no tocar productor ni error handlers.
- [x] 5.2 Preparar el mapper de Catálogo con aceptación solo de OrderCheckoutProgressed v1/v2. Verificar `OrderEventMessageMapperTest`, `CheckoutProgressV2ConsumerIT` y regresión `OrderEventsConsumerIT`: progreso válido no altera product_sales_view ni va al DLT; versiones no soportadas conservan rechazo. Mantener datos personales fuera del DTO y documentar excepción acotada.
- [x] 5.3 Ampliar `CheckoutProgressConsumersIT` y añadir `CheckoutInvoiceProgressSupportIT`; verificar los cuatro lectores con fixtures v1/v2, duplicados y reordenación, sin cambios comerciales ni DLT de mensajes válidos. Cubrir HTTP 200 del soporte y detalle estrictamente idéntico, último contador publicado y contador final mayor de tres; actualizar descripción de consistencia en docs/lab-s22 sin añadir campos HTTP.

## 6. Regresión integrada y entrega

- [x] 6.1 Ejecutar en serie los unitarios/IT focalizados de `test-plan.md`, todos los IT de ordering/identity/Billing y los IT del módulo de Catálogo afectado; empaquetar antes Pagos como exige el paso 9. Verificar informes remotos, cien compras con expectativas actuales y ninguna factura de flujo antiguo; no atribuir estas pruebas a la futura activación.
- [x] 6.2 Actualizar el grafo tras código con `graphify update .`, validar este change en modo estricto y ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s. Verificar salida completa, ausencia de supresiones/cambios protegidos no humanos y guardar resultados reales en docs/lab-s22; no bajar umbrales.

## Workflow follow-up

- Tras revisión humana, solicitar apply explícitamente; estas tareas no autorizan implementar ahora.
- No crear en este encargo el segundo change. Su propuesta debe fijar los tests de transición de
  CheckoutSaga como primer trabajo de código, productor v2, interpretación de InvoiceIssued,
  política persistida de 30 s para filas activas, reintentos ilimitados/historia acotada y las
  invariantes ampliadas COMPLETED con factura y FAILED sin factura.
- Las nuevas protecciones del harness van en otro change. Solo PERSONA sincroniza o archiva specs
  después de revisar el PR y ejecutar el gate completo.
