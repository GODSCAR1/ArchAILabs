# Lab S22 — SAGA orquestada para el flujo de checkout (Sección 40)

> Enunciado original del máster, más las adaptaciones a este repo al final (decididas por Oscar el 2026-12-04).

En este laboratorio vas a convertir el checkout del proyecto, que hoy encadena llamadas a inventario y a pagos sin ninguna garantía si algo falla a mitad, en una SAGA orquestada: una máquina de estados persistente en el servicio de pedidos, que envía comandos por Kafka, espera respuestas, compensa cuando un paso falla y sobrevive a un reinicio. Dedicarás más tiempo a los caminos de fallo que al camino feliz, porque ahí es donde está el trabajo.

## Contexto

Desde la Sección 35, pedidos, inventario y pagos son servicios separados, cada uno con su base de datos. PlaceOrderService crea el pedido y, a continuación, llama a inventario para reservar y a pagos para cobrar. Si el cobro se rechaza, el stock se queda reservado; si el servicio de pedidos se reinicia entre las dos llamadas, nadie retoma la compra. Tienes ya las piezas para arreglarlo: el outbox y los topics de la Sección 39, consumidores idempotentes, el agregado Order event-sourced de la lección 1 y las vistas de la Sección 36 para consultar el estado.

## Objetivos

- Especificar el checkout como máquina de estados, con pasos, compensaciones y plazos.
- Implementar el orquestador como dominio puro y persistir su estado.
- Comunicar orquestador y participantes con comandos y respuestas por Kafka, a través del outbox.
- Implementar compensaciones idempotentes y conmutativas en inventario y pagos.
- Tratar timeouts, respuestas tardías y compensaciones atascadas.
- Demostrar con tests que la SAGA se recupera de un reinicio sin duplicar cobros.

## Requisitos previos

- Lecciones 1 y 2 de esta sección y laboratorio de la Sección 36.
- Laboratorio de la Sección 39: outbox, relay y consumidores idempotentes funcionando en los tres servicios.
- Suite de integración con PostgreSQL, MongoDB y Kafka en Testcontainers (Sección 26).

## Pasos

### 1. Especifica antes de programar

Crea un change de OpenSpec (Sección 7) para el checkout. En su diseño:

La tabla de pasos, con su tipo, su compensación y su plazo:

| Paso | Servicio | Tipo | Compensación | Plazo |
|---|---|---|---|---|
| Crear pedido PENDING | Pedidos | Compensable | Rechazar el pedido | |
| Reservar stock | Inventario | Compensable | Liberar la reserva | 10 s |
| Cobrar | Pagos | Pivote | Devolver | 30 s |
| Confirmar pedido | Pedidos | Reintentable | | |

El diagrama de estados de CheckoutSaga, incluidos los de compensación y COMPENSATION_STUCK.
Un escenario por transición. Como mínimo: compra completada, stock insuficiente, pago rechazado, timeout de inventario, timeout de pagos con cobro realizado, respuesta duplicada, respuesta tardía y reinicio del orquestador.
Valida con openspec validate y no sigas hasta que cada transición del diagrama tenga su escenario.

### 2. La máquina de estados

En ordering.domain.checkout, implementa CheckoutSaga como en la lección 2, sin Spring ni Kafka: un método on(...) por respuesta, uno para el timeout, y pullCommands(). Escribe primero los tests unitarios, uno por escenario de la spec. Ejecuta PIT (Sección 25) solo sobre este paquete: no pases al paso siguiente con mutantes vivos en las comprobaciones de estado.

### 3. Persistencia de la SAGA

Migración de Flyway en el servicio de pedidos:

```sql
create table checkout_saga (
  id          uuid primary key,
  order_id    uuid        not null unique,
  state       text        not null,
  total       numeric(12,2) not null,
  currency    char(3)     not null,
  deadline    timestamptz,
  version     integer     not null,
  created_at  timestamptz not null default now(),
  updated_at  timestamptz not null default now()
);

create index checkout_saga_deadline on checkout_saga (deadline) where deadline is not null;
```
Define el puerto de salida CheckoutSagaStore (load, save, findOverdue) y su adaptador en adapter.out.persistence, con optimistic locking sobre version: dos respuestas de la misma SAGA procesadas a la vez no pueden pisarse.

### 4. Comandos, respuestas y casos de uso

Define los mensajes (ReserveStock, ReleaseStock, CapturePayment, RefundPayment y sus respuestas) como contratos versionados según las reglas de la Sección 39, todos con sagaId.
Puertos de entrada: StartCheckout y HandleCheckoutReply. Cada servicio de aplicación carga la SAGA, aplica la respuesta, guarda y envía los comandos salientes al outbox en la misma transacción.
Adaptador de entrada adapter.in.event.CheckoutRepliesListener con un @KafkaListener sobre el topic de respuestas, clave de partición sagaId.
POST /api/orders deja de llamar a nadie: crea el pedido en PENDING, arranca la SAGA y responde 202 Accepted con Location hacia el pedido.

### 5. Los participantes

En inventario y en pagos:

Un listener de comandos que llama a un caso de uso y deja la respuesta en el outbox del propio servicio.
StockReservation y el pago como entidades con estado, con identificador derivado del sagaId.
Compensaciones que cumplen las tres propiedades de la lección 2. En pagos, la devolución usa una clave de idempotencia derivada del sagaId frente al FakePaymentGateway.
Para cada compensación, cuatro tests de integración: normal, duplicada, antes que la acción y acción tardía después de la compensación.

### 6. Timeouts

Añade el job de adapter.in.scheduler que busca SAGAs vencidas con for update skip locked y llama a HandleCheckoutTimeout. Implementa la tabla de decisiones de la lección 2. Hazlo configurable (shop.checkout.*) para poder usar plazos de milisegundos en los tests.

Programa el FakePaymentGateway para que, según el importe, apruebe, rechace, no responda o cobre y no responda. El último caso es el que verifica que un timeout de cobro termina en devolución.

### 7. Reinicio del orquestador

Escribe el test que justifica toda la persistencia:

Arranca una compra y espera a que la SAGA esté en CAPTURING_PAYMENT.
Detén los listeners del servicio de pedidos (KafkaListenerEndpointRegistry.stop()) para simular la caída, dejando que pagos responda.
Arráncalos de nuevo.
Con Awaitility, comprueba que la SAGA llega a COMPLETED, que el pedido está CONFIRMED y que en pagos hay exactamente un cobro.
Después, a mano con docker compose: mata el contenedor de pedidos a mitad de una compra, levántalo y observa cómo continúa. Guarda la salida en docs/lab-s22.md.

### 8. Historial y estado para el cliente

Comprueba que el stream del pedido (lección 1) recoge cada paso: OrderPlaced, StockReserved, PaymentCaptured, OrderConfirmed, o sus equivalentes de fallo con el motivo.
Proyecta el estado de la compra en order_details (Sección 36) para que el cliente, tras el 202, vea procesando, confirmado o rechazado con su motivo.
Añade un endpoint de soporte, protegido con la autoridad correspondiente (Sección 19), que devuelva el historial de un pedido y el estado de su SAGA.

### 9. Mide los caminos de fallo

Ejecuta cada escenario de la spec de extremo a extremo y rellena:

| Escenario | Estado final SAGA | Pedido | Stock disponible | Cobrado menos devuelto |
|---|---|---|---|---|
| Compra completada | COMPLETED | CONFIRMED | inicial menos pedido | total |
| Stock insuficiente | FAILED | REJECTED | inicial | 0 |
| Pago rechazado | FAILED | REJECTED | inicial | 0 |
| Timeout de pagos con cobro | FAILED | REJECTED | inicial | 0 |
| Reinicio a mitad | COMPLETED | CONFIRMED | inicial menos pedido | total |

Las dos últimas columnas son las invariantes de negocio de la SAGA: conviértelas en aserciones de un test que ejecute cien compras con resultados aleatorios y compruebe al final que el stock y el dinero cuadran.

### 10. Hazlo con un agente y protege el loop

Pide a un agente que añada un paso reintentable al final, emitir la factura, a partir de la spec actualizada, escribiendo primero los tests de transición. Revisa si respetó el orden respecto al pivote y si su paso puede fallar por negocio (no debería). Anótalo en docs/lab-s22.md.

| Capa | Qué añades |
|---|---|
| Guide | Spec con tabla de pasos y diagrama; ADR (siguiente número libre) con la decisión de orquestar y de usar mensajes; reglas de compensaciones en AGENTS.md |
| Verify (rápido) | Tests unitarios de CheckoutSaga y PIT sobre domain.checkout en ./verify-quality.sh --fast |
| Verify (completo) | Tests de compensaciones, timeouts, reinicio y el test de invariantes en ./verify-quality.sh --full |
| Verify (arquitectura) | ArchUnit: domain.checkout sin Spring ni Kafka; ningún @Transactional en clases que usen clientes HTTP de otros servicios |
| Verify (zona protegida) | La spec del checkout y el test de invariantes en protect-verify.sh |

## Criterios de evaluación

| Criterio | Peso |
|---|---|
| Spec con máquina de estados y un escenario por transición | 15% |
| Orquestador como dominio puro, persistido en la misma transacción que sus comandos | 20% |
| Compensaciones idempotentes y conmutativas, con sus cuatro tests | 25% |
| Timeouts tratados como no lo sé, incluido el cobro sin respuesta | 15% |
| Recuperación tras reinicio sin cobro duplicado | 15% |
| Test de invariantes, historial del pedido y análisis del paso hecho con el agente | 10% |

## Pistas

- Si tras un pago rechazado el stock no vuelve, mira si ReleaseStock llegó al topic: lo más probable es que el comando se enviara fuera de la transacción que guardó el estado.
- Si aparece un cobro duplicado tras el reinicio, el participante de pagos no está deduplicando por sagaId.
- Si dos respuestas simultáneas dejan la SAGA en un estado imposible, falta el optimistic locking en checkout_saga.
- Si el test de timeout es inestable, estás usando el reloj del sistema: inyecta un Clock y plazos cortos.
- Si una SAGA se queda en RELEASING_STOCK para siempre, el participante no responde a las compensaciones duplicadas: tiene que responder siempre.
- Si no sabes en qué orden compensar, vuelve al diagrama: la respuesta está en las transiciones, no en el código.

## Referencias

- microservices.io · Saga
- microservices.io · Transactional outbox
- Spring for Apache Kafka · @KafkaListener Annotation
- Spring Framework · Task Execution and Scheduling
- PostgreSQL · SELECT ... FOR UPDATE SKIP LOCKED
- Awaitility · Usage
- OpenSpec

---

## Adaptaciones a este repo (decididas el 2026-12-04)

El enunciado da por hechas piezas que este repo no tiene. Decisiones:

1. **Inventario sigue siendo un módulo de ordering-service** (`com.codeja.master_acdc.inventory`, mismo proceso y misma base de datos), pero participa en la SAGA **como si fuera remoto**: recibe `ReserveStock`/`ReleaseStock` por Kafka y responde por su propio outbox. No llama al orquestador ni a `ordering` en memoria. El ADR debe recoger el compromiso: con la misma base de datos bastaría una transacción local ("la mejor SAGA es la que no necesitas"); se acepta para dejar el módulo listo para extraerse y por el objetivo del lab.
2. **payments-service no tiene Kafka ni outbox**: hay que añadirlos, junto con la captura, la devolución y el `FakePaymentGateway` del paso 6. Hoy solo autoriza por HTTP (`POST` de autorizaciones).
3. **`Order` no es event-sourced** (JPA). El "stream del pedido" del paso 8 se sustituye por el **historial de eventos del pedido que ya sale por el outbox** (`ordering.order-events`), ampliado con los pasos de la SAGA (reserva, cobro, fallos con motivo).
4. **Un solo `POST /api/orders`, como pide el lab**: crea el pedido en PENDING, arranca la SAGA y responde 202 con `Location`. Se retira `POST /api/orders/{id}/confirmation` (cambio incompatible que se acepta en oasdiff).
5. Nombres reales del repo: los adaptadores van en `infrastructure.adapters.in.*` / `infrastructure.adapters.out.*` (no `adapter.in.event`); la siguiente migración de ordering es la **V18** (la V17 es el contraer del lab S24, rama `lab/s24-deuda`). Decisión del 2026-12-05: la V18 es para las reservas de inventario como participante (change 3b, que llega antes) y `checkout_saga` pasa a la **V19** (orquestador); el siguiente ADR libre es el **0021**.
6. El change abierto `handle-stock-shortage-after-payment` (lab S19) no forma parte de este lab y no se toca.

## Referencia de la lección 2 (para el agente)

Máquina base (ampliable en la spec):

```
                    StockReserved              PaymentCaptured
 RESERVING_STOCK ─────────────────► CAPTURING_PAYMENT ─────────────────► COMPLETED
        │                                   │
        │ StockRejected                     │ PaymentDeclined
        ▼                                   ▼
      FAILED ◄────────────────────── RELEASING_STOCK
                   StockReleased
```

- Cada `on(...)` empieza comprobando el estado: una respuesta duplicada, tardía o fuera de estado se ignora.
- Estado de la SAGA + comandos salientes en la **misma transacción** (fila de `checkout_saga` + outbox). Nunca `kafkaTemplate.send` directo.
- Todos los mensajes llevan `sagaId`: correlación **y** clave de partición.
- El orquestador coordina; las reglas de negocio (stock, importes) las decide cada participante.
- Orden: compensables → pivote (cobrar) → reintentables (confirmar; después, la factura del paso 10). Un reintentable no puede fallar por negocio.

Tres propiedades de toda compensación:

1. **Idempotente:** actúa sobre una entidad con estado (reserva `ACTIVE`/`RELEASED`/`CONSUMED`), no sobre un contador; la repetida no hace nada **y responde igualmente**. Con la pasarela, clave `refund-{sagaId}`.
2. **Conmutativa con su acción:** si `ReleaseStock` llega antes que `ReserveStock`, se registra la reserva como `RELEASED` (`cancelledBeforeCreation`) y el `ReserveStock` tardío se rechaza.
3. **No falla por negocio:** si una regla lo impediría, limita la duración de la SAGA, nunca la compensación.

Timeouts (plazo guardado en la fila; job con `SKIP LOCKED` que lanza la transición de timeout):

| Estado al vencer | Qué significa | Qué se hace |
|---|---|---|
| RESERVING_STOCK | No se sabe si se reservó | `ReleaseStock` (seguro aunque no se hubiera reservado) |
| CAPTURING_PAYMENT | No se sabe si se cobró | Nunca suponer que no: `RefundPayment` idempotente y después `ReleaseStock` |
| RELEASING_STOCK (y demás compensaciones) | La compensación no responde | Reintentar; tras N intentos, `COMPENSATION_STUCK` (no terminal) + alerta con `sagaId` y paso |

- Un timeout es "no lo sé", nunca un rechazo.
- Un `PaymentCaptured` tardío no hace avanzar la SAGA, pero la devolución se envía **siempre que la SAGA haya llegado a pedir el cobro**.
- Compensaciones en orden inverso y solo de lo que llegó (o pudo llegar) a ejecutarse.
- `COMPENSATION_STUCK` se resuelve con un comando administrativo que relanza el paso, nunca con un UPDATE manual.
