# Proposal

## Why

La cadena retry + circuit breaker + bulkhead del cobro (ADR 0023) solo se verifica hoy contra stubs de WireMock en proceso. El paso 8 del lab S25 exige demostrar que esas garantías se sostienen con **fallos de red reales** inyectados entre el servicio de pagos y la pasarela (latencia, corte), sin tocar la zona protegida de infraestructura de tests.

## What Changes

- **IT de extremo a extremo en la raíz** que lanza el participante real de Pagos (el JAR hijo) llamando a la pasarela simulada **a través de un proxy Toxiproxy**, para provocar tres fallos de red reales: pasarela lenta (latencia de 30 s), pasarela caída (corte de red) y recuperación (restablecer el proxy sin reiniciar nada).
- **Sobrescritura del circuito configurable por test**: hoy el JAR hijo arranca con el circuito sin evaluarse (decisión de la persona para los guardianes de la SAGA). Los nuevos IT arrancan el participante con el circuito evaluable y esperas cortas, sin cambiar lo que reciben los guardianes.
- **Separación de la URL de llamada y la URL del oráculo** en el soporte del participante: la llamada HTTP va por Toxiproxy, pero el oráculo monetario sigue leyendo el diario de la pasarela directamente.
- **Soporte de test nuevo** que gestiona el ciclo de vida del proxy Toxiproxy (crear, aplicar tóxicos, cortar/restablecer) como recurso por test, sin tocar la infraestructura común protegida.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `payment-gateway`: escenarios de extremo a extremo que fijan el comportamiento de la cadena de resiliencia ante fallos de red reales (presupuesto de tiempo, apertura del circuito y fallo rápido, recuperación sin reinicio), incluida la no degradación de las consultas de pedidos y la ausencia de conexiones retenidas en transacción.

## Impact

- **Solo tests de la raíz** (`src/test/java/com/codeja/master_acdc/ordering/`): el participante real, su soporte de ciclo de vida y un IT nuevo con su soporte de Toxiproxy. Sin cambios de código de producción, ni migraciones, ni contratos, ni propiedades.
- **Dependencia** `org.testcontainers:testcontainers-toxiproxy` ya presente en el `pom.xml` raíz (test scope); no se añade ninguna dependencia.
- **Zona protegida intacta**: no se tocan `TestcontainersConfiguration`, `IntegrationTest`, `CheckoutPaymentsLedger`, `CheckoutFailurePathsSupport` ni las propiedades de producción. El proxy y su red se resuelven dentro del soporte de test nuevo.

## Non-goals

- No cambiar el comportamiento de producción de la cadena de resiliencia: ya está especificado en `payment-gateway` y verificado con WireMock.
- No alterar la sobrescritura del circuito que reciben los guardianes de la SAGA (se mantiene por defecto intacta).
- No añadir escenarios nuevos a `checkout-saga` ni `payments-checkout`: la semántica de pasarela no disponible ya está especificada allí.
- No ejecutar la carga de k6 ni el paso 9 del lab (eso es `bench/`, medido por una persona).
- No crear una `Network` compartida ni un bean nuevo en la infraestructura común protegida.
