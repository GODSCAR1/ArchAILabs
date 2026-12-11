# Tasks

## 1. Hacer configurable el participante real

- [x] 1.1 Añadir `paymentGatewayJournalUrl` al registro `Connections` de `CheckoutPaymentsParticipant` y usar esa URL para construir el `WireMock` del oráculo en `gateway()`; `PAYMENTS_GATEWAY_URL` sigue usando `paymentGatewayUrl`. Verificación: `CheckoutPaymentsParticipantIT` en verde (el oráculo sigue leyendo el diario de WireMock directo).
- [x] 1.2 Añadir a `CheckoutPaymentsParticipant` la sobrescritura del circuito como parámetro opcional con valor por defecto igual al JSON de los guardianes (`minimum-number-of-calls=10000, sliding-window-size=10000`); `launch()` usa el JSON configurado. Verificación: `CheckoutPaymentsParticipantIT` en verde con el default intacto y `CheckoutPaymentsParticipantTest` (guarda del JAR) sin cambios.
- [x] 1.3 En `CheckoutPaymentsSupport`, exponer ganchos protegidos `paymentGatewayUrl()`, `paymentGatewayJournalUrl()` y `resilienceApplicationJson()` con los valores por defecto actuales, y hacer que `connections()` y `openParticipant()` los usen. Verificación: `CheckoutFailurePathsIT` (guardián) y `CheckoutPaymentsParticipantIT` en verde sin cambio de comportamiento.

## 2. Soporte de Toxiproxy por test

- [x] 2.1 Crear `CheckoutPaymentsToxiproxySupport` (abstracto, extiende `CheckoutFailurePathsSupport`): crea el `ToxiproxyContainer` y su proxy en `@BeforeEach`, lo cierra en `@AfterEach`, y sobreescribe `paymentGatewayUrl()` (proxy), `paymentGatewayJournalUrl()` (WireMock directo) y `resilienceApplicationJson()` (circuito evaluable: `minimum-number-of-calls=5`, `sliding-window-size=10`, `wait-duration-in-open-state=1s`). Verificación: el IT del grupo 3 arranca y el proxy queda sano.
- [x] 2.2 Añadir a `CheckoutPaymentsParticipant` (editable) un método que cuente las conexiones `idle in transaction` en `pg_stat_activity` de su base dedicada, y un acceso al fichero de log. Verificación: aserción del escenario de latencia (ninguna conexión retenida) y del escenario de corte (línea `circuit-breaker paymentGateway state CLOSED -> OPEN`).

## 3. Escenarios de extremo a extremo

- [x] 3.1 Escenario de latencia: aplicar latencia de 30 s al proxy, enviar un cobro y asertar que se rinde dentro del presupuesto (~8,4 s, medido < 12 s) con estado incierto, que no queda ninguna conexión `idle in transaction` y que `GET /api/orders/{id}` responde 200 durante el fallo. Verificación: `CheckoutPaymentsToxiproxyIT` con `@DisplayName("La pasarela lenta se rinde dentro del presupuesto")`.
- [x] 3.2 Escenario de corte: cortar el proxy, abrir el circuito (5 fallos inmediatos), crear un checkout y asertar que termina `FAILED` con motivo de pasarela no disponible en pocos segundos y que el oráculo no registra ningún cargo. Verificación: `CheckoutPaymentsToxiproxyIT` con `@DisplayName("La pasarela caída abre el circuito y falla rápido sin cargo")`.
- [x] 3.3 Escenario de recuperación: restablecer el proxy y asertar que, transcurrido `wait-duration-in-open-state`, una nueva captura es correcta sin reiniciar el proceso. Verificación: `CheckoutPaymentsToxiproxyIT` con `@DisplayName("Recuperación tras restablecer la red")`.

## 4. Verificación integrada

- [x] 4.1 Ejecutar los IT de raíz afectados en el homelab (el JAR de pagos se empaqueta antes): `bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutPaymentsToxiproxyIT,CheckoutPaymentsParticipantIT,CheckoutFailurePathsIT -Dspotbugs.skip -Dpmd.skip'`. Verificación: los tres IT en verde.
- [x] 4.2 Ejecutar `bash ./verify-quality.sh --fast` en verde y registrar en `docs/lab-s25.md` el resultado de los tres escenarios de extremo a extremo (paso 8). Verificación: Verify `--fast` en verde y nota revisada.

## Workflow follow-up

- Una persona revisa el PR y, cuando proceda, ejecuta `verify-quality.sh --full` (incluye los IT de Toxiproxy en la capa correspondiente) y archiva el change.
