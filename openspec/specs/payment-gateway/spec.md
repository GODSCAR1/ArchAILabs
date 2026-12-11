# payment-gateway Specification

## Purpose
Contrato HTTP de la pasarela de pagos externa simulada: operaciones de captura y devolución idempotentes por clave `Idempotency-Key` y selección del resultado por importe.

## Requirements

### Requirement: Captura HTTP idempotente
La pasarela SHALL exponer una operación de captura que recibe el importe y la moneda y la clave de idempotencia `capture-{sagaId}` en la cabecera Idempotency-Key. Ante una clave repetida con la misma operación e importe, SHALL devolver el resultado original sin registrar un segundo cargo.

#### Scenario: Captura aprobada responde 200
- **WHEN** se captura un importe distinto de los especiales con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 200 y registra un único cargo para esa clave

#### Scenario: Captura rechazada responde 400
- **WHEN** se captura el importe de rechazo con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 400 indicando tarjeta rechazada y no registra cargo

### Requirement: Devolución HTTP idempotente
La pasarela SHALL exponer una operación de devolución que recibe la clave `refund-{sagaId}` en la cabecera Idempotency-Key. Ante una clave repetida, SHALL devolver el resultado original sin registrar una segunda devolución.

#### Scenario: Devolución aceptada responde 200
- **WHEN** se devuelve un cargo existente con la clave `refund-{sagaId}`
- **THEN** la pasarela responde 200 y registra una única devolución para esa clave

### Requirement: Selección del resultado por importe
La pasarela SHALL seleccionar el resultado de la captura por importe, por igualdad numérica y no por escala decimal: 10.00 aprobado, 20.00 rechazado, 30.00 no procesada sin cargo y 40.00 cobro sin respuesta. Los demás importes SHALL aprobarse.

#### Scenario: Los cuatro importes seleccionan sus resultados
- **WHEN** se capturan 10.00, 20.00, 30.00, 40.00 y un importe distinto
- **THEN** se obtienen 200, 400, 503, sin respuesta HTTP y 200 respectivamente

#### Scenario: La captura no procesada responde 503 sin cargo
- **WHEN** se captura el importe 30.00 con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 503 indicando no procesada y no registra cargo

#### Scenario: El cobro sin respuesta registra el cargo
- **WHEN** se captura el importe 40.00 y la pasarela cobra sin devolver respuesta HTTP
- **THEN** queda registrado un cargo para esa clave y no hay respuesta de captura

### Requirement: Reintento de fallos transitorios con la misma clave

Ante un fallo transitorio de la pasarela (503, 500, 502, 504, error de conexión o timeout), la captura SHALL reintentarse con la misma clave de idempotencia sin duplicar el cobro. Un 200 posterior SHALL ser definitivo. Un rechazo por tarjeta (400) SHALL no reintentarse.

#### Scenario: Fallo transitorio de la pasarela (503 y después 200)
- **WHEN** la pasarela responde 503 en el primer intento y 200 en el siguiente para la misma clave
- **THEN** la captura queda aprobada y se registran dos llamadas con la misma clave de idempotencia
- **AND** queda un único cargo

#### Scenario: La tarjeta rechazada no se reintenta
- **WHEN** la pasarela responde 400
- **THEN** la captura queda rechazada con una única llamada
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Circuito abierto ante fallos sostenidos

Tras fallos sostenidos de la pasarela, el circuito SHALL abrirse y las capturas siguientes SHALL fallar rápido sin llegar a la pasarela. Transcurrido el plazo de espera en abierto, el circuito SHALL permitir una nueva llamada y recuperarse sin reiniciar nada.

#### Scenario: Pasarela caída abre el circuito
- **WHEN** la pasarela está caída y se capturan varios pagos
- **THEN** el circuito se abre y los pagos siguientes fallan en menos de 100 ms sin llegar a la pasarela

#### Scenario: Recuperación tras el plazo de espera en abierto
- **WHEN** la pasarela se recupera y transcurre el plazo de espera en abierto
- **THEN** una nueva captura vuelve a ser correcta sin reiniciar el proceso

### Requirement: Concurrencia limitada

La captura SHALL limitar las llamadas simultáneas a la pasarela; por encima del límite, las llamadas SHALL rechazarse rápido sin llegar a la pasarela y sin abrir el circuito.

#### Scenario: Veinticinco pagos simultáneos con la pasarela lenta
- **WHEN** llegan veinticinco capturas simultáneas con la pasarela lenta
- **THEN** veinte quedan en curso y cinco se rechazan sin llegar a la pasarela
- **AND** el circuito no se abre por esos rechazos

### Requirement: Resultado incierto tras agotar los reintentos

Tras agotar los reintentos, el resultado SHALL ser incierto si algún intento envió la petición, aunque el último fuera una conexión rechazada o un 503. Solo los fallos que no enviaron la petición SHALL ser «seguro que no se cobró».

#### Scenario: Primer intento más lento que el timeout y segundo 200
- **WHEN** el primer intento tarda más que el timeout de lectura y el segundo responde 200 con la misma clave
- **THEN** la captura queda aprobada con un único cargo y ambas llamadas llevan la misma clave

#### Scenario: Agotados los reintentos con la petición enviada
- **WHEN** todos los reintentos fallan después de enviar la petición
- **THEN** el resultado es incierto y no se descarta un cobro

### Requirement: Fallback por indisponibilidad sin cobro

Cuando el circuito está abierto o el límite de concurrencia está lleno, la captura SHALL fallar con «seguro que no se cobró», distinguiendo pasarela no disponible de capacidad excedida.

#### Scenario: Circuito abierto no cobra
- **WHEN** el circuito está abierto
- **THEN** la captura falla con pasarela no disponible sin llegar a la pasarela
- **AND** el pedido y el stock permanecen sin cambios

#### Scenario: Capacidad excedida no cobra
- **WHEN** el límite de concurrencia está lleno
- **THEN** la captura falla con capacidad excedida sin llegar a la pasarela
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Presupuesto de tiempo acotado

El peor caso de la cadena —intentos, timeouts por intento y esperas— SHALL ser muy inferior al plazo de 30 s del cobro en la SAGA.

#### Scenario: La pasarela lenta falla dentro del presupuesto
- **WHEN** la pasarela responde con una latencia de 30 s
- **THEN** cada captura falla dentro del presupuesto de tiempo, muy por debajo de los 30 s

### Requirement: Transición del circuito registrada en el log

Payments SHALL registrar en el log, a nivel INFO, cada transición de estado del circuito `paymentGateway` con el formato exacto `circuit-breaker paymentGateway state <DESDE> -> <HACIA>`.

#### Scenario: El circuito registra sus transiciones de estado
- **WHEN** el circuito `paymentGateway` transita de estado, por ejemplo de CLOSED a OPEN
- **THEN** se registra una línea INFO con el texto exacto `circuit-breaker paymentGateway state CLOSED -> OPEN`

### Requirement: Resiliencia de extremo a extremo ante fallos de red reales

Ante un fallo de red real inyectado entre el servicio de pagos y la pasarela simulada (latencia o corte), la cadena de resiliencia del cobro SHALL sostener sus garantías de extremo a extremo: rendirse dentro del presupuesto de tiempo, fallar rápido sin cargo cuando el circuito se abre, y recuperarse sin reiniciar el proceso.

#### Scenario: La pasarela lenta se rinde dentro del presupuesto

- **WHEN** se introduce una latencia de red de 30 s entre el servicio de pagos y la pasarela
- **THEN** cada cobro se rinde dentro del presupuesto de tiempo, muy por debajo de los 30 s del plazo del cobro
- **AND** la consulta de un pedido sigue respondiendo 200 durante el fallo
- **AND** ninguna conexión del servicio de pagos queda retenida en transacción

#### Scenario: La pasarela caída abre el circuito y falla rápido sin cargo

- **WHEN** se corta la red entre el servicio de pagos y la pasarela y se crean checkouts
- **THEN** el circuito se abre y los checkouts siguientes terminan fallidos con motivo de pasarela no disponible en pocos segundos
- **AND** no se registra ningún cargo para esos checkouts
- **AND** el pedido queda rechazado y el stock queda liberado, sin devolución

#### Scenario: Recuperación tras restablecer la red

- **WHEN** se restablece la red y transcurre el plazo de espera en estado abierto
- **THEN** una nueva captura vuelve a ser correcta sin reiniciar el proceso
