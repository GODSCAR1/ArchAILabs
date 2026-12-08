# checkout-support Specification

## Purpose
Permitir a Atención explicar el recorrido registrado de una compra y a Administración reactivar su compensación atascada sin repetir la compra ni sustituir estados manualmente.

## Requirements

### Requirement: Consulta de soporte desde vistas

GET `/api/orders/{id}/support` SHALL exigir `order:read-any` y devolver identidad, estado del pedido, historial registrado y último progreso de SAGA proyectado. SHALL leer solo vistas, sin consultar datos de escritura ni servicios remotos. SHALL documentar consistencia eventual y no prometer estado vivo transaccional.

#### Scenario: Soporte obtiene historial y progreso proyectados
- **GIVEN** un pedido ajeno al actor con detalle completo y pasos de compra proyectados
- **WHEN** SUPPORT o ADMIN consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con id, estado, eventos registrados y SAGA con sagaId, estado, versión, reintentos, plazo, paso y motivo cuando correspondan
- **AND** el resultado coincide con la vista aun si el estado de escritura ya avanzó; no lee datos de escritura ni llama a otros servicios y no modifica pedido ni stock

#### Scenario: Consulta distingue ausencia y detalle incompleto
- **WHEN** un actor con lectura global consulta GET `/api/orders/{id}/support` para un id inexistente o no UUID, o para un detalle incompleto
- **THEN** ausencia o id inválido responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`
- **AND** un detalle incompleto responde HTTP 503 con type `https://api.master-acdc.dev/problems/order-projection-pending` y `Retry-After: 1`, nunca HTTP 200
- **AND** pedido, SAGA, historial, comandos y stock permanecen sin cambios

### Requirement: Historia honesta anterior al despliegue

La consulta SHALL conservar y mostrar los hechos históricos disponibles sin fabricar pasos intermedios. Sin progreso proyectado SHALL devolver `saga: null`, que significa ausencia de información proyectada y no prueba ausencia de SAGA. SHALL identificar las entradas históricas sin identidad de integración como legadas.

#### Scenario: Pedido anterior no inventa pasos de compra
- **GIVEN** un detalle completo anterior al productor de progreso, con historia de estados pero sin progreso de SAGA proyectado
- **WHEN** SUPPORT consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200, `saga: null` e historia disponible identificada como legada cuando corresponda
- **AND** no deduce que nunca existió SAGA ni inventa reserva, cobro, timeout, fecha o motivo; pedido y stock no cambian

### Requirement: Relanzamiento administrativo durable

POST `/api/orders/{id}/checkout/compensation-retry` SHALL exigir `order:retry-compensation`. Solo desde COMPENSATION_STUCK SHALL reactivar el paso conservado, reiniciar reintentos y plazo y registrar su compensación y progreso conjuntamente. SHALL responder 202 sin cuerpo con Location de soporte, después del commit, sin ejecutar otra reserva o captura ni modificar stock dentro de la petición.

#### Scenario: ADMIN reactiva exclusivamente la compensación atascada
- **GIVEN** una compra COMPENSATION_STUCK en anulación de cobro o liberación de stock
- **WHEN** ADMIN solicita POST `/api/orders/{id}/checkout/compensation-retry`
- **THEN** recibe HTTP 202 sin cuerpo y Location `/api/orders/{id}/support`
- **AND** se confirma solo la compensación correspondiente con sagaId original, motivo conservado, contador cero y nuevo plazo; queda registrado el relanzamiento
- **AND** el pedido sigue PENDING y el stock no cambia dentro de la petición; el comando remoto podrá completarse después

#### Scenario: Relanzamiento fuera de atasco no tiene efectos
- **GIVEN** una compra en cualquiera de los otros seis estados
- **WHEN** ADMIN solicita POST `/api/orders/{id}/checkout/compensation-retry`, incluso repitiendo un relanzamiento aceptado antes
- **THEN** recibe HTTP 409 con type `https://api.master-acdc.dev/problems/checkout-compensation-not-stuck`
- **AND** no reinicia el paso ni añade eventos o comandos; pedido, SAGA, plazo, reintentos y stock permanecen sin cambios

#### Scenario: Relanzamiento sin compra no crea una
- **WHEN** ADMIN solicita POST `/api/orders/{id}/checkout/compensation-retry` con id de pedido no UUID, inexistente o existente sin SAGA
- **THEN** recibe HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`
- **AND** no crea una compra ni mensajes y pedido, historial y stock permanecen sin cambios

#### Scenario: Relanzamientos concurrentes confirman un solo efecto
- **GIVEN** dos solicitudes ADMIN que cargaron la misma versión atascada
- **WHEN** compiten en POST `/api/orders/{id}/checkout/compensation-retry`
- **THEN** una recibe HTTP 202 y la perdedora HTTP 409 con type `https://api.master-acdc.dev/problems/checkout-conflict`
- **AND** existe un solo relanzamiento confirmado y una compensación nueva; la perdedora no modifica pedido, SAGA, historial, comandos ni stock

#### Scenario: Fallo técnico revierte el relanzamiento completo
- **WHEN** falla el almacenamiento del progreso, evento o comando durante POST `/api/orders/{id}/checkout/compensation-retry` autorizado
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/checkout-unavailable` y `Retry-After: 1`
- **AND** conserva COMPENSATION_STUCK, versión, motivo, plazo y presupuesto anteriores, sin evento ni comando parcial; pedido y stock permanecen sin cambios

### Requirement: Soporte interpreta espera de factura desde progreso publicado

El soporte SHALL mostrar el último progreso v1/v2 proyectado, incluidos espera de factura, plazo y retries publicados, sin consultar escritura. SHALL distinguir pedido PAID de compra todavía ISSUING_INVOICE. Con historia acotada, retries SHALL significar el último contador publicado, no cada intento actual. El detalle del cliente y las autoridades SHALL permanecer sin cambios.

#### Scenario: Soporte muestra pedido pagado con factura pendiente
- **GIVEN** un detalle completo PAID y un progreso v2 de solicitud de factura ya proyectado
- **WHEN** SUPPORT o ADMIN consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con pedido PAID y SAGA ISSUING_INVOICE, retries cero y plazo proyectado
- **AND** el cliente propietario obtiene HTTP 200 en GET `/api/orders/{id}` con el mismo cuerpo de detalle previo, sin estado de factura ni sagaId
- **AND** ambas lecturas dejan pedido, stock, dinero y comandos sin cambios

#### Scenario: Aviso proyectado no inventa intentos ni historia
- **GIVEN** un progreso de aviso por tres vencimientos proyectado y reintentos posteriores aún no publicados
- **WHEN** SUPPORT consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con retries tres y el plazo del último progreso publicado, sin prometer contador o plazo vivos
- **AND** la historia solo contiene solicitud y aviso una vez, sin rellenar los reintentos intermedios ni consultar escritura; pedido y stock permanecen sin cambios

#### Scenario: Emisión proyectada conserva contador final y tolera histórico mezclado
- **GIVEN** historia v1/v2 y un progreso v2 de factura emitida con cinco reintentos
- **WHEN** se proyecta también un progreso antiguo y SUPPORT consulta GET `/api/orders/{id}/support`
- **THEN** recibe HTTP 200 con SAGA COMPLETED sin plazo y retries cinco, manteniendo PAID y la historia deduplicada
- **AND** no reconstruye ni modifica la SAGA de escritura, el pedido, el stock o el dinero ni genera comandos de factura
