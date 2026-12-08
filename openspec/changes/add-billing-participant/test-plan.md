# Test plan

Estado: plan de pruebas, **no evidencia de ejecución**. Los nombres nuevos son clases previstas.
Los escenarios deben usar `@DisplayName("<nombre exacto>")` y métodos
`should_<comportamiento>_when_<condición>`. El mismo escenario puede tener prueba de dominio y de
frontera, pero un unitario no acredita persistencia, Kafka ni reinicio de proceso.

## 1. Matriz de escenarios

| Delta | Scenario / DisplayName exacto | Test previsto o existente que se amplía | Comprobación decisiva |
|---|---|---|---|
| billing-checkout | Emisión conserva los datos fijados | `InvoiceTest`, `IssueInvoiceServiceTest`, `BillingParticipantIT` | Identidad, importe exacto, moneda y fecha; respuesta válida, sin tocar otros contextos |
| billing-checkout | Duplicados conservan factura y fecha originales | `InvoiceTest`, `BillingIdempotencyIT` | Mismo/distinto eventId, reinicio de adaptador; una factura y respuesta por recepción válida |
| billing-checkout | Reutilización incompatible se conserva como anomalía | `InvoiceTest`, `BillingParticipantIT` | Variar pedido/importe/moneda; DLT, factura original idéntica, sin respuesta nueva |
| billing-checkout | Fallo de respuesta revierte la emisión | `IssueInvoiceServiceTest`, `BillingAtomicityIT` | Fallo al persistir outbox: ni factura ni respuesta; reentrega deja ambas una vez |
| billing-checkout | Dos comandos concurrentes emiten una sola factura | `BillingConcurrencyIT` | Carrera sobre sagaId sin fila: una factura, mismo issuedAt, dos recepciones confirmadas |
| billing-checkout | Respuesta pendiente sobrevive al reinicio | `BillingRelayIT` | Recrear relay/adaptador contra filas persistidas y observar publicación original; no llamar a esto reinicio de JVM |
| billing-checkout | Fallo tras enviar permite reenviar sin duplicar emisión | `BillingRelayIT` | ACK antes de fallo de marcado: fila pendiente y mismo eventId/contenido tras reenvío |
| billing-checkout | Participante instalado conserva el checkout anterior | `BillingCheckoutIsolationIT`, regresión `CheckoutCompletedIT` | COMPLETED/PAID antiguo, cero facturas/comandos IssueInvoice y solo progreso v1 |
| checkout-messaging-contracts | Contratos de factura conservan correlación e importe | `BillingMessagingContractTest` | Metaschema, ambos ejemplos, cero/máximo/25.3000, campos extra y contratos previos intactos |
| checkout-messaging-contracts | Mensaje de factura inválido no produce efectos | `BillingMessagingContractTest`, `BillingCommandMapperTest`, `BillingParticipantIT` | Nulos, tipos, UUID, fecha, clave y decimales; DLT sin factura ni respuesta |
| checkout-messaging-contracts | Canal de factura queda preparado sin productor de comandos activo | `BillingKafkaConfigurationTest`, `BillingParticipantIT`, `CheckoutMessagingContractDocumentationTest` | Declaraciones por dueño, seis particiones, retención/grupo y documento de entrega preparatoria |
| checkout-messaging-contracts | Veneno y caída del destino de fallos no pierden comandos | `BillingFailureHandlingTest`, `BillingDeadLettersIT` | DLT confirmado antes de offset; infraestructura ilimitada, inesperadas 100/200/400, presupuesto no reiniciado |
| order-events-contract | Progreso v2 representa solicitud aviso y factura emitida | `CheckoutProgressV2ContractTest`, `OrderSupportEventMapperTest` | Tres pasos, plazos y retries 0/3/5/máximo; compensaciones siguen 0..3 |
| order-events-contract | Progreso v1 no adopta vocabulario de factura | `CheckoutProgressV2ContractTest`, regresión `CheckoutProgressContractTest` | v1 idéntico y nuevo vocabulario rechazado en v1 |
| order-events-contract | Progreso v2 incoherente se rechaza | `CheckoutProgressV2ContractTest`, `OrderSupportEventMapperTest`, `CheckoutInvoiceProgressSupportIT` | Enum desconocido, retries fraccionario, deadline ausente/indebido y combinaciones incoherentes |
| order-events-contract | Los seis tipos tienen contrato y ejemplo | `OrderEventsContractTest` existente | Mantener todos los pares de ciclo de vida publicados, sin reemplazarlos por v2 |
| order-events-contract | Versión contractual distinta de la versión del pedido | `OrderEventsContractTest` existente | version 1 con aggregateVersion 5 sigue válido |
| order-events-contract | Sobre incompleto o incompatible se rechaza | `OrderEventsContractTest` existente | Ningún campo obligatorio relajado; rechazo sin efectos |
| order-events-contract | Solo el progreso incorpora versión contractual dos | `CheckoutProgressV2ContractTest`, mappers de ordering/Catálogo | Aceptar progreso v2, rechazar OrderConfirmed v2 |
| order-events-contract | Cuatro consumidores aceptan el progreso aditivo | `CheckoutProgressConsumersIT`, `OrderEventsConsumerIT` de Catálogo | Mantener aceptación v1 y campos extra, sin efectos comerciales |
| order-events-contract | Cuatro consumidores aceptan progreso v2 sin activar su productor | `CheckoutProgressConsumersIT`, nuevo `CheckoutProgressV2ConsumerIT` en Catálogo | Fixture v2 por Kafka real; deduplicación y v2→v1 antiguo; tres vistas idénticas y sin DLT |
| order-events-contract | Versiones no soportadas conservan el rechazo previo | tests de mappers, `CheckoutInvoiceProgressSupportIT`, `CheckoutProgressV2ConsumerIT` | Progreso v99 y ciclo de vida v2 siguen en DLT, sin mutación |
| checkout-support | Soporte muestra pedido pagado con factura pendiente | `CheckoutInvoiceProgressSupportIT`, `OrderSupportControllerTest` | GET soporte 200 PAID/ISSUING_INVOICE; GET detalle 200 estrictamente idéntico, sin sagaId |
| checkout-support | Aviso proyectado no inventa intentos ni historia | `CheckoutInvoiceProgressSupportIT`, `OrderSupportViewMongoMapperTest` | GET 200 conserva último snapshot retries=3; solicitud/aviso una vez, sin SQL de respaldo |
| checkout-support | Emisión proyectada conserva contador final y tolera histórico mezclado | `CheckoutInvoiceProgressSupportIT`, `OrderSupportViewMongoMapperTest` | GET 200 COMPLETED, retries=5 y sin deadline; evento antiguo no retrocede vista |

## 2. Datos, bordes y ausencia de efectos

- Moneda COP y una moneda de tres letras admitida por contrato; importes 0, 25.30/25.3000 y
  99999999999999999.99, más negativos, 25.301 y superior al máximo.
- UUID distintos de sagaId/orderId para no asumir que siempre coinciden. invoiceId derivado de sagaId
  en esta simulación; el DTO de respuesta no necesita consultar el pedido para construirlo.
- Primera fecha con Clock.fixed; cambiar reloj antes del duplicado y comprobar issuedAt original.
- `restore` sin eventos pendientes; dos `pullEvents` consecutivos dejan segunda colección vacía
  y primera inmutable. Creación y repetición de eventos siempre dentro del agregado.
- Concurrencia con barrera/latches y límite de espera, no `Thread.sleep` ni reflexión privada.
  PostgreSQL/Kafka reales, sin H2, repositorios simulados ni relax de locks.
- Para cada rechazo comparar factura/outbox previos y pedido/stock intactos. El dinero no se
  deduce de una respuesta: no se ejecuta ningún comando de pagos desde Billing.
- Contratos con decimal exacto (BigDecimal), sin convertir importes a double. Copias de ejemplos
  v2 idénticas al canónico publicado por PERSONA. Añadir campos extra no cambia el significado.
- Las pruebas de lectores usan fixtures v2, **no el productor v2 real**. Preparan el sistema,
  no demuestran el nuevo flujo de la SAGA ni facturación integrada de cien compras.
- En v2, probar retries=4/5 y 2147483647 donde corresponde a emisión, rechazarlos en compensación;
  no debilitar tests de v1 para admitirlos. La saturación del contador de escritura se prueba
  únicamente en el segundo change, sin agotar ni detener reintentos.

## 3. Política de errores y relay

Unitarios de la política con tiempo virtual/controlado: clasificación causal completa y prioridad
de veneno; tres inesperadas entre transitorias; liberación del presupuesto al recuperar/revocar/cerrar.
IT con infraestructura real: entrada ilegible, clave inválida, storage transitorio que después
recupera, DLT indisponible que impide avance y reenvío tras fallo de marcado.
No abrir un contexto Spring para cada fallo; usar los recursos/spies comunes aprobados por PERSONA.

Dos relays concurrentes no publican la misma fila a la vez ni adelantan respuestas pendientes de
una saga; otras sagas progresan. Un replay del relay puede entregar dos veces el mismo mensaje y
eso no equivale a dos facturas. La prueba de reinicio aquí recrea componentes con datos durables;
no afirmar que mató la JVM. El reinicio orquestado con facturación es aceptación del segundo change.

## 4. Comandos de futura implementación — siempre homelab

Ejecutar de uno en uno, nunca suites con infraestructura en paralelo. No ejecutar ahora los tests
nuevos: todavía no existen porque este encargo es solo planificación.

Unitarios del módulo y contratos:

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest="com.codeja.master_acdc.billing.**.*Test,CheckoutProgressV2ContractTest,OrderSupportEventMapperTest,OrderProjectionEventMapperTest" -Dsurefire.failIfNoSpecifiedTests=false'
```

IT focalizados raíz:

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.billing.**.*IT,CheckoutProgressConsumersIT,CheckoutInvoiceProgressSupportIT,CheckoutCompletedIT,IntegrationTestInfrastructureIT,SchemaIT"'
```

Catálogo (comandos desde el payload remoto, POM de ese servicio):

```bash
bash scripts/remote-run.sh './mvnw -f catalog-service/pom.xml -B test -Dtest=OrderEventMessageMapperTest -Dsurefire.failIfNoSpecifiedTests=false'
bash scripts/remote-run.sh './mvnw -f catalog-service/pom.xml -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutProgressV2ConsumerIT,OrderEventsConsumerIT'
```

Antes de la regresión completa raíz que incluye el paso 9, empaquetar Pagos con la guarda vigente:

```bash
bash scripts/remote-run.sh './mvnw -f payments-service/pom.xml -B clean package -DskipTests'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.billing.**.*IT,com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT"'
```

El empaquetado no cuenta como tests ejecutados. Mantener `CheckoutFailurePathsIT` y sus cien compras
con las expectativas actuales: este change aún no activa facturas. Las invariantes ampliadas,
transiciones y crash/reinicio de la SAGA con factura serán del segundo change.
Ejecutar también los IT del módulo de Catálogo afectado y finalmente:

```bash
bash ./verify-quality.sh --fast
```

`verify-quality.sh` ya delega al homelab. No arrancar tests en el PC si falla el remoto. `--full`
lo ejecuta PERSONA antes del PR. No añadir skip de tests, supresiones ni editar protecciones.

## 5. Evidencia exigida al implementar

Guardar en docs/lab-s22.md comandos, foto remota, clases/métodos realmente ejecutados, número de
tests/fallos, una factura por saga en duplicados, ninguna factura por compras del flujo antiguo,
aceptación v1/v2 por los cuatro lectores y muestras de historial acotado proyectado.
Separar evidencia de este participante de la futura aceptación completa con factura.
Hasta ejecutar esa implementación, ninguna fila de esta matriz se da por cubierta.
