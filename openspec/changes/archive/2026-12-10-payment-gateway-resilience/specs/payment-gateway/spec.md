# Spec Delta

## ADDED Requirements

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
