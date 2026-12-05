# Design

## Context

Motivación y alcance: [proposal.md](proposal.md). Referencia: `docs/lab-s22-enunciado.md`, incluidos «Adaptaciones a este repo» y «Referencia de la lección 2». Contrato: [checkout-saga](specs/checkout-saga/spec.md).

### Checkout observado, no supuesto

| Pieza actual | Comportamiento comprobado |
|---|---|
| `ordering/application/CreateOrderService.java` | Construye con `Order.place`, ordena líneas para reservar y solo guarda/publica si `StockReserver` devuelve RESERVED. Ante insuficiencia o producto desconocido no persiste pedido. |
| `ordering/infrastructure/adapters/out/inventory/StockReserverAdapter.java` | Traduce líneas y llama en proceso a `InventoryFacade.reserve`. |
| `inventory/api/InventoryFacade.java` | Reserva/libera con `TransactionTemplate`, propagación REQUIRED; una reserva rechazada marca rollback. |
| `ordering/infrastructure/config/OrderingConfiguration.java` | Envuelve creación y reserva en la misma transacción; conecta las fases de pago con transacciones cortas. |
| `ordering/application/ConfirmOrderService.java` | Busca pedido propio, valida PENDING, reutiliza importe o consulta precios y llama por HTTP a autorizar fuera de la transacción. |
| `ordering/application/OrderPaymentPhasesService.java` | `start`: PAYING e intento; `abandon`: PENDING conservando importe/reserva; `settle`: PAID y `OrderConfirmed`. |
| `ordering/domain/model/Order.java` y `OrderStatus.java` | Agregado JPA, no event-sourced. Estados PENDING/PAYING/PAID/SHIPPED/CANCELLED/REFUNDED; no existen CONFIRMED ni REJECTED. |
| `ordering/infrastructure/adapters/out/inventory/OrderCancelledListener.java` | Liberación síncrona dentro de la transacción de cancelación. No debe reutilizarse para compensar un rechazo de SAGA y liberar dos veces. |

Rutas anteriores relativas a `src/main/java/com/codeja/master_acdc/`. Los tests existentes `CreateOrderServiceTest`, `ConfirmOrderServiceTest` y `OrderPaymentPhasesServiceTest` fijan esos comportamientos. No se refactorizan en esta entrega.

Inventario sigue dentro de ordering-service y usa su misma BD; payments-service hoy solo autoriza por HTTP y no tiene Kafka/outbox. La historia del pedido ya publicada en `ordering.order-events` sustituirá al «stream event-sourced» del enunciado. El change abierto `handle-stock-shortage-after-payment` no se toca.

## Goals / Non-Goals

**Goals:**
- Cerrar el modelo completo de coordinación, incluidos casos anómalos, sin confundir estado de SAGA con estado de pedido.
- Implementar después un núcleo determinista, recuperable desde datos y observable mediante comandos y snapshot.
- Hacer trazable cada flecha del diagrama hasta un escenario y su test de dominio.

**Non-Goals:**
- En esta entrega no hay atomicidad real, deduplicación de participantes, recuperación del broker ni garantía real sobre stock/dinero: se especifican para la integración posterior.
- No se añade un framework de máquinas de estados, motor genérico, bus en memoria, repositorio fake como sustituto de persistencia ni puertos que todavía no se necesitan.

## Decisions

### 1. Decisiones confirmadas por Oscar

Se consultaron explícitamente estos puntos antes de crear los artefactos:

1. **Pasos locales sin estados propios.** `ConfirmOrder` y `RejectOrder` salen por `pullCommands()`. El servicio futuro aplica los comandos locales a `Order` dentro de la transacción que guarda SAGA y outbox. Si falla, se revierte todo y se reentrega la respuesta. No hay `CONFIRMING_ORDER` ni `REJECTING_ORDER`; se descartan por introducir esperas artificiales dentro del mismo servicio.
2. **Dos compensaciones con presupuesto propio.** `REFUNDING_PAYMENT` espera 30 s; `RELEASING_STOCK`, 10 s. Tres reintentos adicionales al envío inicial; cada paso empieza en cero. El cuarto vencimiento sin respuesta deja `COMPENSATION_STUCK`, sin deadline, conservando paso y motivo y emitiendo alerta con sagaId/paso.
3. **Recuperación desde atasco.** Una respuesta válida del paso atascado permite continuar. Un comando administrativo relanza ese mismo paso con cero reintentos y deadline renovada. No hay UPDATE manual ni reintento automático estando atascado.
4. **Pedido confirmado = PAID.** No renombrar a CONFIRMED. `REJECTED` será terminal y se aplicará al llegar a FAILED; durante compensación/atasco sigue PENDING. PAYING queda solo para históricos y el flujo antiguo hasta su retirada posterior.
5. **Sin ventana de reintento de pago en esta SAGA.** Tras rechazo definitivo se libera inmediatamente y se rechaza al confirmar la liberación; otra compra necesita otro pedido. Es una decisión acotada de este lab con **H4 aún abierto para negocio**, responsables Lucía (ventas) y Marta (almacén). Si piden una ventana, será otro change con un nuevo estado de espera antes de liberar.
6. **Importe recibido, no calculado.** El dominio recibe total y moneda inmutables. La integración fijará precios de catálogo una sola vez al arrancar `StartCheckout` en POST `/api/orders`. H8 (precio mientras está en carrito y cupones), de Lucía y Jorge, sigue abierto y fuera del dominio nuevo.
7. **Cobro tardío.** En REFUNDING_PAYMENT se ignora. En RELEASING_STOCK, FAILED o COMPENSATION_STUCK se reemite el mismo `RefundPayment` si alguna vez se pidió cobrar, sin cambiar progreso. Si nunca se pidió cobrar se ignora. En COMPLETED el duplicado no anula una compra válida. Las demás respuestas fuera de estado se ignoran.
8. **Correlación equivocada = error.** Toda entrada con sagaId distinto lanza excepción de dominio antes de evaluar estado, sin efectos ni pérdida de comandos pendientes.
9. **Cancelación fuera de esta máquina.** Un PENDING con SAGA en curso tendrá bloqueo semántico; el futuro endpoint responderá 409 «pedido en proceso». No se añade una entrada de cancelación. H7, de Andrés/Marta/Jorge, permanece abierto para la política general.
10. **Reinicio de dominio, no prueba real de caída.** Aquí se prueba `restore` y continuación sin repetir comandos; el reinicio real con un único cobro se exige en la integración.

### 2. Pasos de la SAGA completa

| Paso | Servicio | Tipo | Compensación | Plazo |
|---|---|---|---|---|
| Crear pedido PENDING e iniciar SAGA | Pedidos, ordering-service | Compensable | Rechazar pedido conservando identidad y motivo | Local en la transacción de inicio; sin espera/deadline remota |
| Reservar stock | Inventario, módulo de ordering-service tratado como remoto | Compensable | `ReleaseStock`, incluso ante resultado desconocido | 10 s desde entrada en RESERVING_STOCK |
| Cobrar | payments-service | Pivote | `RefundPayment` para anular el cobro incierto; no una devolución comercial | 30 s desde entrada en CAPTURING_PAYMENT |
| Confirmar pedido a PAID | Pedidos, ordering-service | Reintentable, no falla por negocio | No aplica | Local en la transacción que procesa `PaymentCaptured`; reentrega si rollback |
| Anular cobro incierto | payments-service | Compensación idempotente | Repetir la misma anulación | 30 s por envío; inicial + 3 reintentos por timeout |
| Liberar reserva | Inventario, módulo de ordering-service | Compensación idempotente | Repetir la misma liberación | 10 s por envío; inicial + 3 reintentos por timeout |
| Rechazar pedido a REJECTED con motivo | Pedidos, ordering-service | Compensación local reintentable, no falla por negocio | No aplica | En la transacción que alcanza FAILED, nunca antes |
| Alertar sobre compensación atascada | Pedidos/operación | Señal de intervención, no progreso de compra | Relanzamiento administrativo del paso o respuesta válida pendiente | Sin deadline ni reintento automático de SAGA |

Plazos suministrados al dominio; los valores anteriores son la política del lab y más adelante procederán de `shop.checkout.*`. El pivote separa acciones compensables de confirmación reintentable: tras un `PaymentCaptured` aceptado en CAPTURING_PAYMENT se completa, no se abre una nueva decisión de negocio. La anulación del timeout cubre el resultado **desconocido**, no un rechazo del paso local.

### 3. Diagrama de estados de CheckoutSaga

`requested` significa que se emitió `CapturePayment` alguna vez; se conserva al restaurar. `retry < 3` cuenta reintentos adicionales, no el envío inicial. Todos los guards presuponen sagaId correcto.

```mermaid
stateDiagram-v2
    [*] --> RESERVING_STOCK: T01 place / ReserveStock
    RESERVING_STOCK --> CAPTURING_PAYMENT: T02 StockReserved / CapturePayment
    CAPTURING_PAYMENT --> COMPLETED: T03 PaymentCaptured / ConfirmOrder
    RESERVING_STOCK --> FAILED: T04 StockRejected / RejectOrder
    CAPTURING_PAYMENT --> RELEASING_STOCK: T05 PaymentDeclined / ReleaseStock
    RESERVING_STOCK --> RELEASING_STOCK: T06 timeout vencido / ReleaseStock
    CAPTURING_PAYMENT --> REFUNDING_PAYMENT: T07 timeout vencido / RefundPayment
    REFUNDING_PAYMENT --> RELEASING_STOCK: T08 PaymentRefunded / ReleaseStock
    RELEASING_STOCK --> FAILED: T09 StockReleased / RejectOrder
    REFUNDING_PAYMENT --> REFUNDING_PAYMENT: T10 timeout vencido, retry menor que 3 / RefundPayment
    RELEASING_STOCK --> RELEASING_STOCK: T11 timeout vencido, retry menor que 3 / ReleaseStock
    REFUNDING_PAYMENT --> COMPENSATION_STUCK: T12 timeout vencido, retry igual a 3 / Alert
    RELEASING_STOCK --> COMPENSATION_STUCK: T13 timeout vencido, retry igual a 3 / Alert
    COMPENSATION_STUCK --> REFUNDING_PAYMENT: T14 RetryCompensation, paso refund / RefundPayment
    COMPENSATION_STUCK --> RELEASING_STOCK: T15 RetryCompensation, paso release / ReleaseStock
    COMPENSATION_STUCK --> RELEASING_STOCK: T16 PaymentRefunded, paso refund / ReleaseStock
    COMPENSATION_STUCK --> FAILED: T17 StockReleased, paso release / RejectOrder
    REFUNDING_PAYMENT --> REFUNDING_PAYMENT: T18 PaymentCaptured / ignorar
    RELEASING_STOCK --> RELEASING_STOCK: T19 PaymentCaptured, requested / RefundPayment
    FAILED --> FAILED: T20 PaymentCaptured, requested / RefundPayment
    COMPENSATION_STUCK --> COMPENSATION_STUCK: T21 PaymentCaptured, requested / RefundPayment
    RESERVING_STOCK --> RESERVING_STOCK: T22 PaymentCaptured, no requested / ignorar
    RELEASING_STOCK --> RELEASING_STOCK: T23 PaymentCaptured, no requested / ignorar
    FAILED --> FAILED: T24 PaymentCaptured, no requested / ignorar
    COMPENSATION_STUCK --> COMPENSATION_STUCK: T25 PaymentCaptured, no requested / ignorar
    COMPLETED --> COMPLETED: T26 PaymentCaptured duplicado / ignorar
    RESERVING_STOCK --> RESERVING_STOCK: T27 otras entradas fuera de estado / ignorar
    CAPTURING_PAYMENT --> CAPTURING_PAYMENT: T28 otras entradas fuera de estado / ignorar
    REFUNDING_PAYMENT --> REFUNDING_PAYMENT: T29 otras entradas fuera de estado / ignorar
    RELEASING_STOCK --> RELEASING_STOCK: T30 otras entradas fuera de estado / ignorar
    COMPENSATION_STUCK --> COMPENSATION_STUCK: T31 respuesta ajena al paso / ignorar
    COMPLETED --> COMPLETED: T32 otras respuestas, timeout o RetryCompensation / ignorar
    FAILED --> FAILED: T33 otras respuestas, timeout o RetryCompensation / ignorar
    COMPENSATION_STUCK --> COMPENSATION_STUCK: T34 timeout / ignorar
```

Las flechas T27–T30 excluyen las entradas válidas y `PaymentCaptured`, detalladas aparte. Los timeouts anticipados de los cuatro estados con deadline son no-op adicionales, cubiertos por su escenario transversal; no se confunden con las flechas de vencimiento. Un rechazo de correlación o de datos no es una transición válida. `restore` no ejecuta la flecha T01.

### 4. Matriz transición → escenario → aceptación

Todos estos escenarios son de dominio y tendrán `@DisplayName` con el nombre **exacto** de la spec; una prueba parametrizada ejecutará cada alternativa de guard/estado/motivo indicada, no solo una muestra.

| ID | Entrada/guard y efecto | Escenario de la spec |
|---|---|---|
| T01 | Inicio → reserva | Inicio solicita reservar stock |
| T02 | Reserva aceptada → cobro | Stock reservado inicia el cobro |
| T03 | Cobro aceptado → completar y confirmar | Compra completada |
| T04 | Reserva rechazada → fallar y rechazar | Stock insuficiente |
| T05 | Pago rechazado → liberar | Pago rechazado |
| T06 | Timeout de reserva → liberar | Timeout de inventario |
| T07 | Timeout de cobro → anular | Timeout de pagos con cobro realizado |
| T08 | Anulación aceptada → liberar | Cobro anulado permite liberar stock |
| T09 | Liberación aceptada → fallar y rechazar | Stock liberado termina el rechazo |
| T10 | Reintentar anulación, contadores 0/1/2 | Reintento de anulación de cobro |
| T11 | Reintentar liberación, contadores 0/1/2 | Reintento de liberación de stock |
| T12 | Anulación agota presupuesto → atasco y alerta | Anulación de cobro agota reintentos |
| T13 | Liberación agota presupuesto → atasco y alerta | Liberación de stock agota reintentos |
| T14 | Relanzar anulación atascada | Relanzamiento administrativo de anulación |
| T15 | Relanzar liberación atascada | Relanzamiento administrativo de liberación |
| T16 | Respuesta de anulación atascada → liberar | Anulación confirmada mientras estaba atascada |
| T17 | Respuesta de liberación atascada → rechazar | Liberación confirmada mientras estaba atascada |
| T18 | Cobro tardío con devolución en curso → no-op | Cobro tardío mientras se anula |
| T19 | Cobro tardío mientras libera, requested → anular sin avanzar | Cobro tardío mientras se libera tras pedir cobro |
| T20 | Cobro tardío en FAILED, requested → anular sin avanzar | Cobro tardío tras fallo que pidió cobro |
| T21 | Cobro tardío en atasco, requested → anular sin avanzar | Cobro tardío con compensación atascada tras pedir cobro |
| T22 | Cobro no solicitado durante reserva → no-op | Cobro no solicitado durante la reserva |
| T23 | Cobro no solicitado durante liberación → no-op | Cobro no solicitado mientras se libera |
| T24 | Cobro no solicitado en FAILED → no-op | Cobro no solicitado tras fallo de inventario |
| T25 | Cobro no solicitado en atasco → no-op | Cobro no solicitado con liberación atascada |
| T26 | Cobro duplicado en COMPLETED → no-op | Cobro duplicado tras compra completada |
| T27 | Respuestas incompatibles/relanzamiento en reserva | Respuesta fuera de estado durante la reserva |
| T28 | Respuestas incompatibles/relanzamiento en cobro | Reserva duplicada o tardía durante el cobro |
| T29 | Respuestas incompatibles/relanzamiento en anulación | Respuesta fuera de estado durante la anulación |
| T30 | Respuestas incompatibles/relanzamiento en liberación | Respuesta fuera de estado durante la liberación |
| T31 | Respuesta distinta del paso atascado | Respuesta ajena al paso atascado |
| T32 | Restantes entradas en COMPLETED | Respuesta o timeout tras compra completada |
| T33 | Restantes entradas en FAILED | Respuesta o timeout tras compra fallida |
| T34 | Timeout en atasco → no-op | Timeout de compensación atascada no relanza |

Escenarios de dominio adicionales, también obligatorios:
- `Producto desconocido en la reserva`: segunda causa de T04; no perder la distinción existente.
- `Presupuesto independiente al cambiar de compensación`: T08 con presupuesto consumido.
- `Timeout anticipado no actúa`: cuatro estados con deadline, instante `deadline - 1 ns`.
- `Timeout repetido no consume otro intento`: repetir el mismo instante tras T06, T07, T10 y T11.
- `Identificador de otra SAGA se rechaza`: todas las entradas por todos los estados, incluidos terminales.
- `Datos iniciales inválidos se rechazan` y `Estado reconstruido incoherente se rechaza`.
- `Extraer comandos vacía la cola`.
- `Reinicio del orquestador desde estado` y `Reconstrucción de todos los estados conserva decisiones`: incluir cobros tardíos tras restore, ambos pasos atascados y respuestas repetidas tras completar.

Los cuatro escenarios finales de la spec bajo requisitos de «integración posterior» **no** se dan por cubiertos con unitarios: atomicidad, compensaciones reales, reinicio real e invariantes. Se reservan IT reales en changes posteriores; no se añaden a las tareas implementables de este.

### 5. Dominio puro mínimo

Ubicación: `src/main/java/com/codeja/master_acdc/ordering/domain/checkout/`; tests reflejados en `src/test/java/.../ordering/domain/checkout/`. Leer el `package-info.java` de `ordering.domain` y documentar el paquete nuevo, manteniendo JSpecify/NullAway y la separación de ADR 0012.

- `CheckoutSaga`: `final`, constructor privado, fábrica `place(...)` con datos de inicio, política e instante, y `restore(snapshot)` sin emisión de comandos. No modifica ni contiene `Order`; coordina otro agregado mediante comandos locales.
- `CheckoutState`: los siete estados del diagrama. `COMPLETED` y `FAILED` no avanzan de estado; FAILED aún puede reiterar una anulación por cobro tardío.
- `CheckoutCommand`: tipo sellado con records `ReserveStock`, `CapturePayment`, `RefundPayment`, `ReleaseStock`, `ConfirmOrder`, `RejectOrder` y `AlertCompensationStuck`. Todo record incluye sagaId; los comandos de negocio llevan orderId y el payload mínimo que necesitan.
- `CheckoutReply`: tipo sellado con records `StockReserved`, `StockRejected`, `PaymentCaptured`, `PaymentDeclined`, `PaymentRefunded`, `StockReleased`. Todos llevan sagaId. `StockRejected` distingue insuficiencia/producto desconocido.
- `CheckoutTimeout` y `RetryCompensation`: entradas de dominio correlacionadas, no endpoints ni scheduler. El relanzamiento deduce el paso del estado conservado; el caller no elige un paso diferente.
- Un `on(respuesta, instante)` por cada respuesta, un `on(timeout, instante)` y un `on(relanzamiento, instante)`. Cada uno valida correlación y después su guard de estado antes de cualquier mutación; el cobro tardío y el paso atascado tienen sus guards explícitos. No usar un dispatcher genérico que oculte estados.
- `pullCommands()`: copia inmutable ordenada y vaciado de la cola. No introduce puerto publicador ni outbox; son efectos pendientes, no eventos de `Order` ni contratos Kafka.
- Snapshot inmutable de datos/progreso y política de plazos. Agrupar datos en records de hasta cinco componentes/parámetros; nada de `Object...`, mapas dinámicos o constructores de compatibilidad.

Reutilizar `OrderLine` y sus validaciones, copiar colecciones y validar pedido/líneas no vacíos ni repetidos. Total `BigDecimal` ya fijado, no negativo, y moneda `Currency`; no volver a calcular ni redondear el importe. `Money` existente no incorpora moneda, por lo que no sustituye al par recibido. No añadir una dependencia ni un modelo monetario genérico.

Motivos cerrados de fallo: insuficiencia de stock, producto desconocido, pago rechazado, timeout de Inventario y timeout de Pagos. Persistir el motivo inicial; un atasco o reintento no lo sobrescribe. No transportar cuerpos remotos ni detalles de riesgo.

**Estado a reconstruir:** sagaId, orderId, líneas, total, moneda, política de cuatro duraciones, estado, deadline opcional, reintentos consumidos, motivo opcional, paso de compensación opcional y `paymentRequested`. No se reconstruye la cola: será responsabilidad del outbox durable. Snapshot/restore no incluyen versionado de BD, timestamps técnicos ni serialización en esta entrega.

Invariantes mínimas del snapshot:
- RESERVING_STOCK: no se pidió cobrar, hay deadline, sin fallo ni compensación.
- CAPTURING_PAYMENT: se pidió cobrar, hay deadline, sin fallo ni compensación.
- REFUNDING_PAYMENT: se pidió cobrar, motivo timeout de Pagos, paso refund, deadline y contador 0..3.
- RELEASING_STOCK: motivo presente, paso release, deadline y contador 0..3; `paymentRequested` distingue fallo de Inventario de fallo de Pagos.
- COMPENSATION_STUCK: motivo y paso presentes, contador 3, sin deadline; el paso refund exige haber pedido cobrar.
- COMPLETED: se pidió cobrar, sin motivo, paso ni deadline.
- FAILED: motivo presente y sin deadline ni paso activo; conserva si se pidió cobrar.
- Fuera de compensación/atasco el contador activo es cero; al entrar en cada paso o relanzarlo se reinicia.

Las pruebas llaman `restore` para verificar su contrato; en producción futura lo invocará únicamente el adaptador de persistencia. Nunca usar restore para iniciar, transicionar o completar un agregado.

### 6. Tiempo, reintentos y cobros tardíos

Pasar `Instant` explícito al dominio. Las capas futuras lo obtendrán de un `Clock` inyectado; unitarios con reloj fijo/instantes explícitos y sin `sleep`. Vencido significa `now >= deadline`; probar `-1 ns`, igualdad y `+1 ns`. Una respuesta válida se decide por estado actual: si todavía no se procesó el timeout no se inventa un cambio solo por mirar el reloj.

Cada envío inicial pone `retries = 0`. Los siguientes tres timeouts emiten reintentos 1/2/3 y renuevan el plazo desde now. Al vencer después del reintento 3 se alerta y queda atascada. El relanzamiento vuelve a emitir el envío inicial con contador cero. No reutilizar contador del paso anterior.

La anulación reiterada por T19/T20/T21 **no consume** el presupuesto de reintentos por timeout, no renueva deadline y no crea otra operación económica: conserva identidad `refund-{sagaId}`. Puede ocurrir tras un rechazo de pago si llegó un cobro contradictorio tardío, porque entonces ya se había pedido cobrar. Se descarta la alternativa de ignorar siempre todo `PaymentCaptured` fuera de estado: dejaría sin protección ese caso. Se descarta anular en COMPLETED: devolvería un cobro legítimo ante un duplicado normal.

### 7. Relación con OrderStatus y API futura

| Progreso de SAGA | Pedido objetivo | Visibilidad y cambio diferido |
|---|---|---|
| RESERVING_STOCK / CAPTURING_PAYMENT | PENDING | «Procesando», no se escribe PAYING en el flujo nuevo |
| REFUNDING_PAYMENT / RELEASING_STOCK | PENDING | Sigue procesando; no se anuncia rechazo antes de compensar |
| COMPENSATION_STUCK | PENDING | Soporte ve paso/estado de SAGA y alerta; no es terminal |
| COMPLETED + ConfirmOrder local | PAID | `OrderConfirmed` existente; equivalencia «CONFIRMED» del lab = PAID |
| FAILED + RejectOrder local | REJECTED | Nuevo estado terminal con motivo y futuro `OrderRejected` v1 |
| Ciclo posterior a la SAGA | SHIPPED / CANCELLED / REFUNDED | Sin cambios ni transiciones en esta máquina |
| Filas y eventos históricos | PAYING y demás estados existentes | No renombrar, reescribir historia ni eliminar enum; eventual contraer posterior |

Los comandos locales se aplican a través de métodos de negocio de `Order`, no poniendo estados desde servicios. Esto requiere trabajo posterior porque hoy `registerPayment` exige PAYING y no existe `reject`. No se añaden esas operaciones aquí.

La integración deberá preservar permisos/propiedad y bloquear la cancelación de un PENDING con SAGA activa, incluido COMPENSATION_STUCK. Reutilizará el contrato de error de estado de cancelación (409, ProblemDetail `https://api.master-acdc.dev/problems/order-not-cancellable`, detalle «pedido en proceso»), sin extender H7. No se implementa ni modifica ahora el endpoint.

### 8. Integración completa posterior, sin implementarla aquí

1. **Decisión humana previa:** ADR 0021 y mapa de contextos antes de nuevos puertos/tablas/relaciones. ADR 0013 fija dueños y shared kernel; ADR 0014 hoy permite efectos por eventos y excepciones síncronas, no los comandos orquestados nuevos. ADR 0015 exige que el pedido no nazca sin reserva; el objetivo nuevo crea PENDING antes de reservar. El ADR nuevo debe reconciliar explícitamente ambas decisiones sin alterar la rotura física tras cobro ni el change de S19.
2. **Persistencia y aplicación:** migración nueva V18 si sigue libre; comprobar secuencia al implementar. Una SAGA por pedido, optimistic locking, deadline y snapshot completo, incluido `paymentRequested`, reintentos y paso atascado. El esquema ilustrativo del enunciado no basta para esos datos. Crear `CheckoutSagaStore` y casos de uso solo en ese change.
3. **Transacción de Pedidos:** cargar SAGA, procesar entrada, extraer comandos, aplicar ConfirmOrder/RejectOrder locales, guardar SAGA, pedido/eventos y comandos remotos/alertas en outbox, todo o nada. Si algo falla se descarta la instancia mutada y se reintenta desde lo confirmado. `pullCommands` no sustituye a un outbox. Confirmar después del pivote se reintenta por rollback/reentrega y no se compensa por un fallo técnico local.
4. **Kafka:** DTO/envelopes versionados propios, mapper al dominio, sagaId como correlación y clave de partición, outboxes y ACK antes de marcar publicado. No publicar directamente desde el servicio. Los tipos de dominio de esta entrega no se serializan como contratos.
5. **Participantes:** Inventario recibe comandos por Kafka y responde por su outbox aunque comparta proceso/BD; no llama a `ordering`. Reserva con estado para que liberar sea idempotente/conmutativo y compense aun antes de reservar. Pagos necesita captura/anulación, estado, Kafka y outbox; anulación con clave `refund-{sagaId}`, y respuesta incluso al repetir. Cuatro IT por compensación: normal, duplicada, antes de la acción, acción tardía tras compensación.
6. **Timeouts/operación:** job con `SKIP LOCKED`, selección de vencidos y llamada al caso de uso con Clock; parámetros `shop.checkout.*`; alerta durable y relanzamiento administrativo autorizado. No hay reintentos automáticos del job sobre COMPENSATION_STUCK. El dominio no decide permisos de soporte.
7. **HTTP e historia:** un POST `/api/orders`, importe fijado al arrancar, respuesta 202 con Location; retirar `/confirmation` con aceptación humana de oasdiff. Nuevo `OrderRejected` v1 y eventos de pasos de SAGA, manteniendo PAID y contratos históricos. Proyectar «procesando/confirmado/rechazado» y soporte. No editar a mano OpenAPI ni contratos protegidos.
8. **Pruebas de integración:** atomicidad/rollback, concurrencia optimista, compensaciones, cobro sin respuesta, cobro tardío tras compensación, atasco/relanzamiento, reinicio real con un solo cobro y cien compras con invariantes de stock/dinero. Ejecutar todos los IT de ordering e identity al conectar/modificar la escritura de pedidos.

Este orden no autoriza implementar los pasos 3–10 del lab en este change.

### 9. Compatibilidad y límites documentados

| Fuente vigente | Diferencia del objetivo | Tratamiento |
|---|---|---|
| `ordering`: creación 201, reserva previa, sin Location; rechazo sin pedido | Futuro 202 con Location, reserva asíncrona y rechazo persistido | Delta de `ordering` y revisión de guardianes/contratos en integración; intacto aquí |
| `order-payment`: endpoint de confirmación, PAYING, autorizar/reintentar y conservar reserva | Inicio único, captura asíncrona, compensar y REJECTED | Delta de `order-payment`, expansión y retirada revisada; intacto aquí |
| `order-payment`: creación sin precios y precio al confirmar | Total fijado al inicio del checkout | Integración deberá definir sus fallos de catálogo y reconciliar ese requisito; no prometer independencia de precios del flujo nuevo |
| `inventory`: liberar suma cantidades | La compensación necesita entidad de reserva e idempotencia por SAGA | Nueva operación de participante y delta; no reutilizar suma ciega para duplicados |
| `payment-authorizations` | Hoy no hay captura/anulación | Nuevas capacidades/contratos del participante, no cambiar autorización existente inadvertidamente |
| `order-events-contract` / `order-read-models` | Nuevo REJECTED y pasos de compra | Expandir consumidores antes de productores; actualizar contratos protegidos por persona |
| ADR 0014/0015, mapa y C4 | Nuevas relaciones/comandos y PENDING anterior a reserva | Decisión humana antes de integración; no modificar ahora los documentos protegidos |

No se crea un delta parcial de las capacidades antiguas para aparentar que se cambió la API: la nueva capability define al coordinador aislado y etiqueta las garantías de integración como futuras. Las specs principales no se sincronizan ni se archivan automáticamente.

### 10. Verificación y PIT acotado

Tests sin Spring, Kafka, mocks de BD ni pasarela. Comparar snapshot completo, comandos exactos (tipo, sagaId, payload y orden) y segunda extracción vacía; no basarse en igualdad por identidad del agregado. Parametrizar todos los estados/entradas inválidas y ambos pasos atascados. Probar también la cola **sin extraer** antes de una entrada ignorada o correlación errónea para detectar que no se borren comandos previos.

Ejecutar los tests de `ordering.domain.checkout` primero y después PIT usando el plugin ya instalado, sin tocar archivos protegidos:

```bash
bash ./mvnw -B test -Dtest='com.codeja.master_acdc.ordering.domain.checkout.*Test'
bash ./mvnw -B org.pitest:pitest-maven:mutationCoverage -DtargetClasses='com.codeja.master_acdc.ordering.domain.checkout.*' -DtargetTests='com.codeja.master_acdc.ordering.domain.checkout.*Test' -Dmutators=STRONGER -DreportsDirectory=target/pit-reports/checkout -DfullMutationMatrix=true
```

Inspeccionar XML/HTML en `target/pit-reports/checkout`: ningún mutante vivo o sin cobertura en guards de estado, sagaId, deadline, presupuesto, paso atascado o `paymentRequested`; comprobar que solo se mutó ese paquete. No bajar umbrales existentes ni excluir guards/mutantes. Un superviviente equivalente se explica a la persona; nunca se etiqueta como muerto ni se avanza con un guard vivo.

Tras implementar: Spotless, tests de arquitectura existentes, `graphify update .` y Verify `--fast` (timeout ≥ 600 s) antes de terminar. PIT de checkout se ejecuta por separado: no está conectado hoy al fast loop. Añadir ese gate a `pom.xml`/Verify, si se solicita más adelante, exige intervención humana.

## Reglas de arquitectura

- `ordering.domain.checkout` solo depende de `java.*`, su propio dominio/`OrderLine` y JSpecify; **sin** Spring, Kafka, JPA, Jackson, HTTP ni tipos de infrastructure/application. Lo vigilan `HexagonalArchitectureTest.domain_is_free_of_frameworks`, `domain_only_depends_on_java_and_domain` y `core_does_not_depend_on_http_clients`.
- No hay nuevas dependencias de `ordering.domain.checkout` hacia `inventory`, payments-service, `catalog` o `identity`, ni un shared kernel nuevo (ADR 0013). `ContextMapTest` y `ModuleBoundariesTest` siguen intactos.
- En la futura integración los adaptadores traducen DTO de transporte ↔ dominio y solo llaman casos de uso; config ensambla. `layers_only_point_towards_the_domain`, `adapters_do_not_know_each_other` e `inbound_adapters_do_not_use_outbound_ports` protegen esas fronteras (ADR 0012/0014).
- Los participantes no importan el dominio de Pedidos. No se leen tablas/colecciones ajenas: `ContextMapTest.no_module_touches_another_modules_persistence` y `TableOwnershipTest`.
- En esta entrega no hay nuevo componente C4 ni relación entre módulos: `CheckoutSaga` es una clase dentro de Pedidos, no un servicio desplegable. No cambiar `workspace.dsl` para dibujar una integración inexistente. Al conectar Kafka/participantes se actualizarán relaciones y vistas dinámicas con evidencia de código y exportación, sin editar diagramas generados.
- No se añaden ni relajan reglas ArchUnit o líneas base protegidas. Las reglas existentes son cobertura automática parcial; la ubicación de mappers y el diseño futuro requieren además revisión humana.

## Risks / Trade-offs

- [Dominio en verde no demuestra dinero/stock reales] → separar escenarios de integración y no declararlos completados en este change.
- [Perder comandos después de `pullCommands`] → integración atómica con outbox y descarte de instancia tras rollback; snapshot nunca sustituye la cola durable.
- [Anulación tardía reiterada sin límite de mensajes] → mantiene la misma operación económica idempotente, no consume presupuesto por timeout y nunca confirma fuera de estado; medir duplicados en integración.
- [Pedido PENDING retenido por atasco] → alerta, estado visible a soporte y respuesta válida/relanzamiento; no anunciar REJECTED antes de restituir.
- [BD compartida permitiría una transacción más simple] → compromiso pedagógico/extracción futura expresamente elegido en las adaptaciones; no se presenta como necesidad técnica actual.
- [Conflictos con contratos y ADR vigentes] → no activar el flujo nuevo ni modificar protegidos en esta entrega; aprobación humana antes de cada integración.
- [H4/H7/H8 siguen abiertos] → aplicar solo las decisiones acotadas confirmadas por Oscar, sin resolver las políticas generales ni afectar al change de rotura de stock.

## Migration Plan

Este change añade solo dominio y tests, sin beans ni callers de producción: no necesita migración de datos, despliegue coordinado ni rollback de efectos. Retirarlo antes de integrarlo consiste en quitar únicamente los archivos nuevos de dominio/tests tras revisión.

La integración futura será expandir-contraer: añadir progreso persistente y estados/eventos soportados por consumidores; revisar contratos y guardianes con una persona; activar el inicio único y bloqueo semántico; retirar el endpoint anterior según la adaptación aprobada. Conservar históricos PAYING/PAID y no reconstruir SAGAs para pedidos antiguos sin una decisión expresa. El rollback de la integración no puede borrar compras en curso: exige drenar o mantener su procesador, no volver ciegamente a la versión antigua.

## Proposal Validation

- `openspec validate specify-checkout-saga-domain --strict`: válido.
- Comprobación de trazabilidad: 34/34 flechas del diagrama tienen fila y escenario exacto; los 48 escenarios aparecen en tareas (44 de dominio y cuatro diferidos a integración).
- `bash ./verify-quality.sh --fast`: ejecutado, **no está en verde**. Los 247 IT ejecutados terminan con errores de preparación: `IntegrationTest.resetProjectionStores`, línea 111, intenta truncar `order_confirmation_outbox` y PostgreSQL responde que la relación no existe. Evidencia en `target/failsafe-reports/`, por ejemplo `com.codeja.master_acdc.identity.AuthFlowIT.txt`.
- No se ha modificado código, migraciones ni la base protegida de integración para eludir el fallo. Hace falta revisión humana del esquema/limpieza común antes de poder cerrar un Verify en verde; este resultado no invalida la sintaxis OpenSpec, pero bloquea afirmar calidad global verificada.
- No se ejecutó PIT de checkout: el paquete y sus tests aún no están implementados.
