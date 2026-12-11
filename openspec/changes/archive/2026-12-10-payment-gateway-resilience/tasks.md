# Tasks

## 1. Autorización de zona protegida (persona)

- [x] 1.1 Escribir las propiedades `resilience4j.*` de producción (instancia `paymentGateway`, valores del design: `maxConcurrentCalls = 6`, `waitDurationInOpenState = 10 s`) y del perfil de test (esperas cortas y `maxConcurrentCalls = 20`). Verificación: arranca payments-service y `PaymentCheckoutConfigurationTest` en verde.
- [x] 1.2 Escribir en `api/events/` el par `payment-unavailable.v1.{schema,example}.json` y ampliar el `reason` de `order-checkout-progressed` (v1/v2) y `order-rejected` (v1) con los dos motivos. Verificación: gate de contratos y `openspec` de `checkout-messaging-contracts`/`order-events-contract`.
- [x] 1.3 Escribir la migración `V3` de payments-service (estados `CAPTURING`/`REFUNDING`/`UNAVAILABLE` y columna `reason`) y `V22` de ordering (`chk_checkout_saga_reason`). Verificación: `SchemaIT` y las migraciones en verde.

## 2. Dominio y tres tramos (payments-service)

- [x] 2.1 Añadir los estados `CAPTURING`, `REFUNDING` y `UNAVAILABLE`, el motivo de indisponibilidad y los dos resultados nuevos; actualizar el agregado (transiciones, `needsGateway*`, re-emisión idempotente). Verificación: test de agregado en `PaymentTest`.
- [x] 2.2 Partir captura y devolución en tres tramos (transacción 1, pasarela fuera de transacción, transacción 2) orquestados en `config`. Verificación: escenarios `@DisplayName("La pasarela lenta no retiene la conexión")` y `@DisplayName("Reenvío del comando no cobra dos veces")`.
- [x] 2.3 Emitir la respuesta de indisponibilidad durable y traducirla en el mapper de respuestas. Verificación: escenarios `@DisplayName("Pasarela no disponible responde sin cobrar")`, `@DisplayName("Capacidad excedida responde sin cobrar")` y `@DisplayName("Captura indisponible duplicada conserva el motivo")`.
- [x] 2.4 Anular un pago no cobrado por indisponibilidad sin llamar a la pasarela. Verificación: escenario `@DisplayName("Anulación de un pago no disponible no llama a la pasarela")`.

## 3. Cadena de resiliencia en el adaptador (payments-service)

- [x] 3.1 Reestructurar el adaptador en un bean anotado (`@Retry`+`@CircuitBreaker`+`@Bulkhead`, instancia `paymentGateway`) que lanza, y la traducción a resultado fuera de la cadena. Verificación: unitarios del adaptador.
- [x] 3.2 Implementar el contexto por llamada de petición enviada y el fallback por motivo (pasarela no disponible / capacidad excedida), solo para captura. Verificación: escenarios `@DisplayName("Agotados los reintentos con la petición enviada")`, `@DisplayName("Circuito abierto no cobra")` y `@DisplayName("Capacidad excedida no cobra")`.
- [x] 3.3 Relanzar el fallo de devolución (circuito abierto, límite de concurrencia lleno o timeout) como infraestructura, sin respuesta de anulación prematura. Verificación: escenario `@DisplayName("Devolución fallida se reintenta como infraestructura")`.

## 4. Respuesta `PaymentUnavailable` en ordering (solo checkout)

- [x] 4.1 Añadir la variante de `CheckoutReply`, los dos motivos y el manejador en la SAGA que libera stock sin devolución. Verificación: escenarios `@DisplayName("Pasarela no disponible libera stock sin devolución")` y `@DisplayName("Capacidad excedida libera stock sin devolución")`.
- [x] 4.2 Actualizar el mapper de respuestas y el validador del detalle; añadir un test de que no se llama a la pasarela para devolver. Verificación: `@DisplayName("Indisponibilidad no se confunde con rechazo por tarjeta")` y test de «no devolución».
- [x] 4.3 Ignorar por estado una respuesta de indisponibilidad tardía con la SAGA en `REFUNDING_PAYMENT`. Verificación: escenario `@DisplayName("Indisponibilidad tardía tras el timeout se ignora")`.

## 5. Escenarios de la pasarela con WireMock

- [x] 5.1 Test `@DisplayName("Fallo transitorio de la pasarela (503 y después 200)")`: dos llamadas, misma clave, un cargo. Verificación: aserción sobre el journal de WireMock.
- [x] 5.2 Test `@DisplayName("Pasarela caída abre el circuito")`: los pagos siguientes fallan en <100 ms sin llegar a la pasarela.
- [x] 5.3 Test `@DisplayName("La pasarela lenta falla dentro del presupuesto")`: con latencia de 30 s, cada captura falla ≪ 30 s.
- [x] 5.4 Test `@DisplayName("Recuperación tras el plazo de espera en abierto")`: una captura correcta sin reiniciar.
- [x] 5.5 Test `@DisplayName("La tarjeta rechazada no se reintenta")`: 400 repetido 50 veces, una llamada por pago y circuito cerrado.
- [x] 5.6 Test `@DisplayName("Veinticinco pagos simultáneos con la pasarela lenta")`: con el perfil de test (`maxConcurrentCalls = 20`), 20 en curso, 5 rechazados, circuito no se abre por los rechazos, con retardo fijo y `CountDownLatch`.
- [x] 5.7 Test `@DisplayName("Primer intento más lento que el timeout y segundo 200")`: misma clave y un único cargo según el oráculo.

## 6. Verificación final

- [x] 6.1 Ejecutar `bash ./verify-quality.sh --fast` en verde y los IT de `payments-service` y `ordering` (incluido `CheckoutFailurePathsIT`), y `bash scripts/remote-run.sh` para los IT en el homelab.

## Workflow follow-up

- Revisar y aprobar la propuesta y las ediciones protegidas (persona).
- Ejecutar `openspec apply` solo cuando la persona autorice la implementación.
