# Design

## Context

Motivación y alcance: `proposal.md`. Decisiones aprobadas: `person/decisions.md`.
El ADR 0013 ya reconoce Facturación; el ADR 0014 prohíbe persistencia ajena; el ADR 0021 fija
mensajes y orden de la SAGA. No se incorpora un undécimo contexto ni un servicio nuevo.

Puntos observados que condicionan el diseño:

- Plantilla del participante: `InventoryCheckoutConfiguration`, `StockReservation`, su adaptador
  de persistencia, `CheckoutReplyOutboxAdapter` e `InventoryCheckoutKafkaRelay`.
- `OrderProjectionEventMapper` (resumen, detalle, ventas diarias) y el mapper homónimo de Catálogo
  rechazan versiones distintas de 1 antes de discriminar el tipo.
- `OrderDetailProjectionListener` invoca además `OrderSupportEventMapper`, que tiene vocabulario
  cerrado y validación v1. `OrderSupportProjectionEvent.Snapshot` también limita retries a tres:
  no basta con cambiar el JSON mapper.
- `OrderSupportProjector`/`OrderSupportMongoMapper`/`OrderSupportViewMongoMapper` y los DTO de soporte
  ya llevan strings de estado/paso y un contador entero. Se conserva la frontera de lectura sin
  importar `CheckoutState` ni `CheckoutSaga`.
- V19 restringe estados, retries y destinatarios del orquestador. No se toca en esta entrega.
- `IntegrationTest` drena outboxes/grupos antes de limpiar tablas; un módulo nuevo requiere ampliar
  esa limpieza común por PERSONA, no crear otro contexto Spring.

## Goals / Non-Goals

**Goals:** participante listo para mensajes, emisión única durable y lectores capaces de consumir
progreso v1/v2 antes de cualquier cambio de productor.

**Non-Goals:** ninguna transición de `CheckoutSaga`, comando nuevo de su dominio, routing de
IssueInvoice en su outbox, interpretación de InvoiceIssued por el orquestador, productor v2,
plazo de factura en políticas existentes, nuevo endpoint o protección del harness.
Los tests de transición de `CheckoutSaga` van primero en el segundo change, no aquí.

## Decisions

### 1. Un participante autónomo en `billing`

Nuevo paquete `com.codeja.master_acdc.billing` con dominio, aplicación y adaptadores propios:

| Zona | Responsabilidad prevista |
|---|---|
| `domain/model` y `domain/event` | `Invoice` final, constructor privado, `place`/`restore`, snapshot inmutable y evento sellado `InvoiceIssued`; repetición compatible conserva factura y vuelve a emitir su respuesta |
| `domain/port` | `Invoices` y `PublishInvoiceEvents`, sin JDBC, Spring ni tipos de transacción |
| `application/port` y `application` | `IssueInvoiceUseCase`, comando/resultado inmutables e `IssueInvoiceService`; cargar o emitir, publicar `pullEvents()` solo si hay eventos |
| `infrastructure/adapters/in/messaging` | Mensaje propio, mapper estricto, listener mínimo y política de fallos local |
| `infrastructure/adapters/out/persistence` | Factura, mapper dedicado y outbox; sin métodos de conversión en entidades/DTO |
| `infrastructure/adapters/out/messaging` | Relay, scheduler y conservación confirmada en DLT |
| `infrastructure/config` | Beans, declaraciones de topics, factories y TransactionTemplate que envuelve el caso de uso |

Usar records para agrupar datos de emisión/identidad y respetar cinco parámetros; leer o crear
`package-info.java` antes de añadir clases. Sin API Java intercontextos ni `billing.api` innecesaria.
No reutilizar clases de Inventory ni excepciones de ordering: reutilizar su patrón, no sus tipos.
No compartir un modelo Java de transporte con los productores.

Alternativas descartadas: efecto local desde ordering (rompe D1 y ADR 0014), nuevo servicio
(coste sin necesidad del lab), generalizar los participantes en una librería (fuera de alcance).

### 2. Datos propios, emisión simulada e idempotencia

Proponer V20 `billing_participant.sql` como siguiente migración libre observada; revalidar el
número al implementar. Es **solo crear** las tablas de Billing:

- `billing_invoice`: invoice_id UUID PK, saga_id UUID UNIQUE, order_id UUID, total NUMERIC(19,2),
  currency CHAR(3), issued_at TIMESTAMPTZ; campos obligatorios y límites del contrato.
- `billing_checkout_outbox`: id de secuencia, saga_id, event_id UUID UNIQUE, occurred_at,
  message JSONB y published_at; índice para pendientes. Solo refiere datos de Billing.

Sin FK, SELECT o JOIN a orders, checkout_saga, stock ni pagos. Compartir servidor/usuario de
infraestructura de raíz no autoriza compartir propiedad de tablas. No se añaden datos fiscales.

Decisión técnica mínima: `invoiceId = sagaId` para esta simulación; son campos distintos con una
derivación determinista, no una numeración fiscal. `issuedAt` sale del Clock inyectado en la primera
emisión y no cambia. Comparar total por valor decimal, no por escala (25.30 y 25.3000 compatibles);
no redondear ni alterar el límite monetario. Un mismo sagaId con otro pedido/total/moneda es veneno
de integración, no una respuesta comercial de rechazo.

Serializar por sagaId incluso cuando aún no hay fila, siguiendo el advisory lock transaccional
con espera acotada de `StockReservationRepositoryAdapter`, con namespace propio de Billing.
La restricción UNIQUE es defensa adicional, no `save` que sobrescriba otra factura.
Se descarta un `find` sin lock seguido de `insert`: pierde la carrera de creación.

La transacción de Billing cubre carga/creación y una respuesta nueva por cada recepción compatible,
incluidos duplicados. Nueva recepción: nuevo eventId de respuesta; reenvío de una fila: mismo
eventId/occurredAt/contenido. `issuedAt` del payload es siempre el original, distinto del instante
de cada nuevo sobre de respuesta. Fallar al guardar el outbox revierte la factura nueva.

### 3. Contratos y transporte sin activar comandos de compra

Los seis archivos de `person/contracts/` son propuestas completas para revisión y copia por
PERSONA a `api/events/`. No son productores ni contratos publicados todavía.

| Tipo | Sobre | Payload |
|---|---|---|
| IssueInvoice v1 | Sobre de comando existente con orderId | total, currency |
| InvoiceIssued v1 | Sobre de respuesta existente, sin orderId requerido | invoiceId, issuedAt |
| OrderCheckoutProgressed v2 | Sobre de evento de pedido, version 2 | Progreso descrito abajo |

`IssueInvoice` usa `billing.checkout-commands`, grupo `billing-checkout`.
Facturación declara comandos y `billing.checkout-commands-dlt`, seis particiones, sin compactación;
comandos retienen 604800000 ms y retention.bytes=-1. Respuestas siguen en
`ordering.checkout-replies`, propiedad de ordering. No se crea otro topic de respuestas.

Mapper: sin coerción de texto/booleanos, enteros/versiones/fracciones truncadas, UUID abreviados o
fechas sin zona; clave textual igual a sagaId, campos adicionales permitidos. Nunca registrar el
cuerpo remoto. Usar errores saneados, sin copiar sus valores.

Relay de Billing: `FOR UPDATE SKIP LOCKED`, lote acotado, no adelantar otra respuesta pendiente
anterior de la misma saga, esperar ACK y marcar published_at en la misma transacción de reclamación.
Un rollback permite reenviar. KafkaTemplate solo en el relay de salida; nada de enviar en la
transacción del caso de uso.

Copiar el comportamiento íntegro de fallos de Inventario: veneno inmediato, infraestructura sin
agotamiento y espera exponencial hasta 30 s, inesperadas con tres reintentos 100/200/400 ms,
prioridad veneno sobre infraestructura en la cadena causal, sin reiniciar el presupuesto por
fallos intercalados; limpiar presupuesto al completar, recuperar, revocar asignación o cerrar.
El offset no avanza hasta ACK del DLT. No se añade una abstracción compartida ni se modifica
ningún manejador protegido existente.

**Frontera de esta entrega:** el orquestador actual todavía no interpreta InvoiceIssued. No se
emiten IssueInvoice en producción ni se anuncia éxito extremo a extremo. Los IT del participante
publican comandos de prueba y observan las respuestas raw; una respuesta de prueba que alcanza
el coordinador antiguo puede clasificarse como tipo no soportado, sin relajar su política.
No se añade un no-op que oculte respuestas futuras ni se fabrican SAGAs esperando factura.
La habilitación del consumidor semántico y del productor de comandos es del segundo change.

### 4. Progreso v2 y validadores conscientes del tipo

Conservar byte a byte todos los contratos v1, incluido progreso. v2 tiene los 14 pasos previos más
INVOICE_REQUESTED, INVOICE_RETRY_WARNING e INVOICE_ISSUED, y añade ISSUING_INVOICE.
Mantiene aggregateVersion observado, sagaVersion positiva y stepIndex 0..1, sin datos de factura,
dinero, líneas ni datos personales.

- INVOICE_REQUESTED: ISSUING_INVOICE, retries=0, deadline presente.
- INVOICE_RETRY_WARNING: ISSUING_INVOICE, retries=3, deadline presente.
- INVOICE_ISSUED: COMPLETED, sin deadline, conserva contador final.
- En el futuro PAYMENT_CAPTURED también podrá observar ISSUING_INVOICE, no COMPLETED prematuro.
- Compensaciones conservan motivo, paso y retries 0..3; COMPENSATION_STUCK mantiene retries=3.
  No se mezcla la factura con CompensationStep ni CheckoutFailureReason.

Se mantiene la representación entera 0..2147483647 del soporte; admitir más de tres solo donde
corresponde a factura. Es un límite de representación, no un presupuesto de intentos. El segundo
change debe continuar reintentando aun al alcanzar ese límite, sin overflow (contador saturado,
observable como «al menos» el máximo), y comprobarlo antes de implementar su aritmética.
No se modifica aquí el contador de escritura de la SAGA.

En `OrderProjectionEventMapper` y `catalog...OrderEventMessageMapper`, discriminar exactamente
`type=OrderCheckoutProgressed` y version 1/2 antes del guard global de versión. Ignorar ese tipo
para las vistas que no lo usan. No admitir OrderConfirmed v2 ni versiones desconocidas.
En detalle, `OrderSupportEventMapper` valida según versión: vocabulario y reglas de v1 sin cambios;
v2 según su schema, sin relajación global. Ajustar `OrderSupportProjectionEvent.Snapshot` para
aceptar los nuevos snapshots válidos, conservando límites de compensación y sin depender del
dominio del coordinador. Probarlo directamente y a través de sus mappers/callers.

El proyector conserva historia por identidad y ordena progreso por (sagaVersion, stepIndex);
un evento antiguo puede completar historia, no reemplazar el último progreso. No ordenar por
version contractual ni incrementar versión de pedido/ETag. Se reutilizan las actualizaciones
atómicas existentes; no cambiar contenedores, grupos, error handlers ni offsets.

El soporte lee solo Mongo. Con eventos espaciados muestra 0 al solicitar, 3 al avisar y el contador
final al emitir; entre ellos no conoce cada intento ni el deadline vivo. No añadir lecturas SQL,
endpoint o mensajes por cada reintento para fingirlo. Esta limitación deriva de D4/D5 y se documenta
en la API existente sin cambiar su estructura.

### 5. Preparación de tests y documentación, sin nuevos controles de harness

PERSONA aplica primero `person/integration-support.md`: tablas, drenado del relay y lag del grupo
Billing en el contexto común. No usar otro @SpringBootTest ni @Import/configuración en subclases.
Los spies que necesiten los IT se añaden a la base para todos, nunca se simula la base de datos.
Mantener el bloqueo entre suites; no ejecutar IT de servicios en paralelo.

`TableOwnershipTest.OWNER` exige registrar las dos tablas: propuesta humana de datos de la regla
existente, no una regla ArchUnit nueva ni una excepción. No regenerar freeze, tocar umbrales ni
ampliar harness. Si un guardián pide otra edición, detenerse antes de implementarla.

Actualizar docs/events, glosario, docs/lab-s22 y workspace.dsl con el componente Billing y sus dos
relaciones hacia PostgreSQL/Kafka, justificadas con archivos futuros de adapters/config; sin
dibujar todavía el paso de compra como activo. Diagramas solo por export.
La autorización del usuario incluye preparar los lectores de Catálogo; su AGENTS aún describe
versiones distintas de 1 como veneno: PERSONA debe confirmar la excepción **solo progreso v2** al
revisar esta propuesta, sin cambios de AGENTS ni nuevos controles en este change.

## Reglas de arquitectura

Dependencias que deben seguir satisfaciendo las reglas existentes, sin editar ArchUnit:

- Billing no importa ordering, inventory, identity, catalog ni pricing, ni viceversa.
  Tampoco comparte `Money`: posee importe/moneda propios y traduce su contrato.
- `billing.domain` solo Java/JSpecify y dominio propio; `application` solo Java y dominio/aplicación.
  Puertos de salida en domain/port, de entrada en application/port; solo interfaces/records.
- Config ensambla; adaptadores de entrada llaman casos de uso, no repositorios/puertos de salida.
  Adaptadores no se importan entre sí; mappers dedicados y package-private.
- Solo Billing nombra `billing_invoice`/`billing_checkout_outbox`; sin acceso a tablas ajenas.
- Kafka solo en infraestructura; eventos creados por el agregado y recogidos por la aplicación.
- Lectores ordering/catalog usan DTOs propios, nunca clases Billing ni dominio de CheckoutSaga.
  La conexión entre contextos es exclusivamente contractual por Kafka (ADR 0014 y 0021).

## Risks / Trade-offs

- [No hay factura fiscal] → nombrar simulación en contrato/documentación; no insinuar validez legal.
- [Billing comparte caída/despliegue con Pedidos] → compromiso aceptado como Inventario, no aislamiento
  de proceso; no justificarlo como tolerancia a caída del servicio entero.
- [Lectores antiguos rechazan v2] → desplegar los cuatro primero y verificar sus DLT; productor sigue v1.
- [Soporte no muestra cada intento] → semántica de último snapshot publicado, sin crecimiento de historia.
- [Respuesta Billing no consumible por coordinador antiguo] → no productor de comandos de compra hasta
  el segundo change; IT de participante verifican contrato, no una compra completada con factura.
- [Nueva tabla no catalogada rompe guardián] → PERSONA registra propietario antes de aplicar V20.
- [Retención operativa de siete días] → deduplicación/respuesta en almacenamiento propio, no prometer
  reconstruir el participante desde topics operativos.

## Migration Plan

1. PERSONA revisa/publica ADR, mapa y seis contratos propuestos; copias exactas de ejemplos para tests,
   registro de propietarios y soporte común. No se abre una ventana implícita.
2. Nueva migración aditiva del participante; no datos de compra ni cambios sobre V19.
3. Desplegar lectores v1/v2 de ordering y catalog-service; verificar fixtures válidos, DLT y regresión v1.
4. Desplegar Billing y sus topics. Puede desplegarse junto a los lectores: no existe aún su productor
   de comandos de compra ni productor de progreso v2.
5. Registrar evidencia y handoff. Solo una propuesta futura y revisada habilitará el paso.

Rollback antes de activación: volver al binario previo dejando tablas/topics/contratos aditivos
conservados; no borrar facturas, filas de outbox ni histórico. Después de activar v2 no se permite
volver a lectores solo-v1 sin un procedimiento del segundo change.

## Handoff: activate-checkout-invoice-step (no creado)

Orden exigido: delta revisado → tests rojos de transición de CheckoutSaga → implementación.
El paso final va después de ConfirmOrder y del pivote CapturePayment; no puede rechazar por negocio.
Su indisponibilidad conserva PAID, stock descontado y dinero retenido; jamás RefundPayment/ReleaseStock.

Allí se añaden espera/plazo, reenvío cada 30 s, WARN desde tercer vencimiento, únicamente tres hitos
de historia y productor v2. Migración expandir agrega invoiceTimeout=PT30S a todas las políticas,
activas incluidas; no reabre COMPLETED/FAILED ni crea facturas retrospectivas. También se amplían
V19 mediante migración nueva para estados/topics/contador si hace falta, nunca editándola.
Reinicio y respuesta perdida reutilizan factura/sagaId, sin otro cobro o reserva.
El lote del paso 9 debe terminar con una factura por COMPLETED y ninguna por FAILED. Mientras haya
PAID esperando factura, las ecuaciones deben contar también esas compras aún no terminales.
