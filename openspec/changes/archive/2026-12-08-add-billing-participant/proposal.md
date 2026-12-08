# Proposal

## Why

El paso 10 del lab S22 necesita un participante de Facturación que aún no existe. Prepararlo y
desplegar lectores compatibles antes de activar su paso permite conservar el checkout actual y
evitar que el progreso v2 se envíe al DLT durante la siguiente entrega.

## What Changes

- Materializar Facturación como módulo `billing` dentro de ordering-service, aislado y comunicado
  por Kafka, con facturas simuladas durables y outbox propios.
- Añadir `IssueInvoice`/`InvoiceIssued` v1: emisión idempotente por sagaId, sin rechazo de negocio,
  conservando importe, moneda y fecha originales al repetirse.
- Preparar los cuatro consumidores de `OrderCheckoutProgressed` para v1/v2; soporte interpreta v2,
  los otros tres no alteran sus vistas al recibirlo. Los demás tipos conservan sus versiones.
- Publicar primero contratos y ejemplos mediante las propuestas PERSONA de `person/`; conservar
  intactos los contratos v1 publicados. No producir progreso v2 ni comandos de factura desde la SAGA.
- Proponer ADR 0022, mapa de contextos, integración de tests comunes y las adaptaciones humanas
  estrictamente necesarias. Los destinos protegidos no se editan por el agente.

## Capabilities

### New Capabilities

- `billing-checkout`: emisión simulada durable, idempotencia, atomicidad y respuestas del
  participante de Facturación.

### Modified Capabilities

- `checkout-messaging-contracts`: contratos y canal del nuevo participante, como extensión del
  inventario previo, sin reescribir los diez mensajes existentes.
- `order-events-contract`: contrato de progreso v2 y aceptación por los cuatro consumidores antes
  de habilitar su productor; v1 sigue válido e idéntico.
- `checkout-support`: lectura de progreso v2 e interpretación honesta de su contador proyectado.

Son **cuatro deltas de capacidad y nueve requisitos añadidos/modificados**, no un cambio del
flujo de checkout. Se mantiene por debajo del límite aproximado de diez requisitos.

## Impact

- Futuro código: `src/main/java/com/codeja/master_acdc/billing/`, migración aditiva de sus propias
  tablas y tests; mappers de consumo en ordering y catalog-service y validación de datos de lectura.
- Contratos: seis archivos nuevos propuestos en `person/contracts/`, destinados a `api/events/`;
  copias de ejemplos para tests. No cambia ningún contrato HTTP ni se añade endpoint.
- Documentación: `docs/events.md`, glosario, `docs/architecture/workspace.dsl` y `docs/lab-s22.md`;
  ADR y mapa de contextos solo a través de PERSONA.
- Infraestructura: mismo proceso, PostgreSQL y Kafka existentes; canal de comandos/DLT nuevos.
  Sin servicio, contenedor, dependencia Maven ni cambio de Compose.
- La migración del participante no toca `checkout_saga`, su política, V19 ni el outbox de comandos
  de Pedidos. Facturación nunca consulta pedidos, stock, pagos o identidad.

## Non-goals

- No crear ahora `activate-checkout-invoice-step`, implementar código, sincronizar specs ni archivar.
- No modificar `CheckoutSaga`, sus transiciones, el productor de progreso ni la respuesta al cobro.
  Las compras actuales siguen llegando a COMPLETED/PAID sin factura en esta entrega preparatoria.
- El segundo change comenzará por tests de transición del dominio: confirmar tras el pivote,
  solicitar factura, esperar en PAID, reintentar cada 30 s sin agotamiento y terminar al recibir
  InvoiceIssued. Allí irán la migración de política para filas activas, WARN desde el tercer
  vencimiento, progreso acotado e invariantes COMPLETED con una factura/FAILED sin factura.
- No emitir facturas fiscales, PDF, impuestos, rectificativas ni facturar retrospectivamente.
- No cambiar cancelación, devoluciones, precios ni los hotspots abiertos H7/H8.
- No añadir protecciones del harness, reglas AGENTS/ArchUnit/PIT/protect-verify ni relajar guardianes.

## Review checklist

- [x] Contexto y specs actuales inspeccionados; decisiones D1–D7 recibidas.
- [x] Separación de participante/lectores frente a activación definida.
- [ ] PERSONA revisa propuesta, deltas, diseño, pruebas y material protegido.
- [ ] Solo después de una nueva petición explícita se inicia apply.
