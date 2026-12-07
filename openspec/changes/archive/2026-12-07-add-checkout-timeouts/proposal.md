# Proposal

## Why

El checkout ya guarda sus plazos y decide cómo compensar un timeout, pero nadie dispara esos vencimientos: una respuesta ausente puede dejar pedido, reserva o cobro pendientes indefinidamente. El change 5 del lab S22 conecta esas decisiones existentes a un disparador durable y seguro entre instancias, conforme al ADR 0021 y la referencia de la lección 2.

## What Changes

- Añadir búsqueda acotada de SAGAs vencidas y procesamiento de timeout con reloj inyectado, reclamación exclusiva, CAS y confirmación atómica de progreso, efectos locales y comandos durables.
- Incorporar un job de entrada en Pedidos, con transacciones independientes por SAGA y cadencia configurable en `shop.checkout.*`; conservar los cuatro plazos y el presupuesto existentes.
- Probar por Kafka los timeouts de reserva y cobro incierto, las respuestas tardías, el agotamiento de ambas compensaciones, las carreras con respuestas y la concurrencia de dos ejecuciones.
- Reutilizar el escenario existente de Pagos para importe 40 seguido de anulación, sin duplicar su implementación ni su spec.
- Documentar la tabla de decisiones aplicada en `docs/lab-s22.md`. Dejar las dos ediciones de propiedades protegidas como tareas PERSONA con contenido exacto.

## Capabilities

### New Capabilities

Ninguna: el comportamiento pertenece a la orquestación existente.

### Modified Capabilities

- `checkout-orchestration`: disparo automático de vencimientos, atomicidad también para timeouts, aislamiento por compra y concurrencia con respuestas; integración de las compensaciones ya definidas en `checkout-saga`.

## Impact

- `ordering.application`, sus puertos y `ordering.domain.port.CheckoutSagaStore`; adaptador JDBC, ensamblado transaccional y nuevo adaptador de entrada scheduler.
- Se reutilizan `CheckoutSaga.on(CheckoutTimeout)`, `CheckoutCommandProcessor`, `checkout_saga`, el índice parcial de V19, `checkout_command_outbox`, relays y contratos actuales. No hay migraciones, tablas, topics ni dependencias nuevas.
- Nuevos unitarios e IT de ordering sobre la base común, sin cambiar su contexto. Regresión de todos los IT de ordering e identity y del IT ya existente de Pagos, exclusivamente en el homelab.
- `application.properties` y `application-test.properties` requieren aplicación humana de las propiedades del scheduler. Los spies necesarios ya existen; no se prevén cambios en guardianes, base de integración, mapa de contextos ni seguridad.
- No cambian endpoints, respuestas HTTP, contratos de mensajes ni fronteras entre contextos (ADR 0013/0014, con la integración por mensajes del ADR 0021).

## Non-goals

- Entrada administrativa para relanzar COMPENSATION_STUCK; su transición de dominio ya existe, pero no se conecta en este change.
- Vista de soporte, historial, vista de cliente e IT de reinicio del orquestador: change 6.
- Rotura de stock tras cobrar, cancelación con devolución, cupones o decisiones sobre H4/H7/H8; no se modifica `handle-stock-shortage-after-payment`.
- Reescribir la máquina de estados, añadir un motor de workflows, leases, una nueva política Kafka o configuración de tests con plazos de milisegundos.

Esta propuesta autoriza solo planificación. La implementación requiere revisión humana y una petición posterior de apply.
