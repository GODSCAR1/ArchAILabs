# Design

## Context

La cadena retry + circuit breaker + bulkhead del cobro ya existe y se verifica en proceso con WireMock (`PaymentGatewayResilienceIT` en `payments-service`). El participante real de Pagos para los IT de raíz se lanza como proceso hijo (`CheckoutPaymentsParticipant`) y hoy arranca con el circuito sin evaluarse (`minimum-number-of-calls=10000`) por `SPRING_APPLICATION_JSON`, porque los guardianes de la SAGA repiten a propósito el cobro sin respuesta. La infraestructura común (`TestcontainersConfiguration`, `IntegrationTest`) y el oráculo monetario (`CheckoutPaymentsLedger`) son zona protegida.

Ver la motivación en `proposal.md` — Why.

## Goals / Non-Goals

**Goals:**

- Provocar fallos de red reales (latencia de 30 s, corte) entre el participante real de Pagos y la pasarela simulada, sin tocar la infraestructura común protegida.
- Verificar de extremo a extremo: presupuesto de tiempo del cobro, apertura del circuito con fallo rápido sin cargo, y recuperación sin reinicio.
- Hacer configurable la sobrescritura del circuito por test, manteniendo intacta la que reciben los guardianes.

**Non-Goals:**

- No cambiar código de producción, migraciones, contratos ni propiedades.
- No añadir `Network` compartida ni bean en la infraestructura común.
- No verificar la no degradación de las consultas con carga (eso es el paso 9, en `bench/`).

## Decisions

### 1. Toxiproxy como recurso por test, no como bean

El contenedor Toxiproxy se crea y se cierra dentro de un soporte de test nuevo (igual que el participante ya lo es), nunca como `@Bean` de `TestcontainersConfiguration`. Así la infraestructura común protegida queda intacta y el proxy vive solo lo que dura el test, aislado por worktree igual que el resto.

### 2. Red: sin `Network` compartida, reusando el puerto publicado de WireMock

WireMock ya está publicado en el host (`wiremockContainer.getHost():getMappedPort(8080)`). El proxy Toxiproxy reenvía a esa dirección de host, y el contenedor Toxiproxy alcanza el host con el mecanismo de acceso al host de Testcontainers (`withAccessToHost(true)` o el extra host `host.docker.internal` = `host-gateway`). El participante (proceso hijo en el host) alcanza el proxy por su puerto publicado. **No hace falta `Network` compartida ni tocar el bean de WireMock**, que es justo lo que protegería un cambio en `TestcontainersConfiguration`.

Alternativas descartadas:

- `Network` compartida + `withNetworkAliases`: requiere meter el bean de WireMock (protegido) en una red; descartada.
- Proxy a la IP interna del contenedor WireMock: frágil (IP por contenedor, red puente por defecto); descartada.

### 3. Separar la URL de llamada de la URL del oráculo

El registro `Connections` gana un segundo campo, la URL del diario (`paymentGatewayJournalUrl`), además de la URL de llamada (`paymentGatewayUrl`). El participante envía `PAYMENTS_GATEWAY_URL` = URL de llamada (por Toxiproxy) y construye el `WireMock` del oráculo con la URL del diario (WireMock directo). Motivo: en el escenario de corte, el proxy está caído pero el oráculo debe seguir leyendo el diario para probar que **no hubo cargo**; si el oráculo pasara por Toxiproxy, la propia red caída lo rompería. `CheckoutPaymentsLedger` no cambia: solo cambia la URL que el participante le entrega.

Los ganchos por defecto (en `CheckoutPaymentsSupport`) devuelven la URL de WireMock directa para ambas, así los guardianes y `CheckoutPaymentsParticipantIT` siguen exactamente igual.

### 4. Sobrescritura del circuito configurable por test

`CheckoutPaymentsParticipant` recibe la sobrescritura del circuito como parámetro opcional (un JSON), con el valor por defecto igual al que reciben los guardianes (`minimum-number-of-calls=10000, sliding-window-size=10000`). El soporte de Toxiproxy pasa una sobrescritura que restaura la evaluación (`minimum-number-of-calls=5, sliding-window-size=10`) y acorta `wait-duration-in-open-state` (p. ej. 1 s) para que la recuperación sea rápida. Retry, bulkhead y timeouts quedan con los valores de producción (ADR 0023 §8), porque esos guardianes ya los ejercitan y el presupuesto de tiempo se calcula con ellos.

### 5. Reutilizar el soporte de caminos de fallo

El IT nuevo extiende `CheckoutFailurePathsSupport` (que a su vez da el participante, `create`, `settle`, `drain`, `fixedTotal`, `sagaState`, `sagaReason` y el oráculo monetario). El escenario de corte crea un checkout completo y espera el estado terminal `FAILED` con motivo de pasarela no disponible; los escenarios de latencia y recuperación operan sobre el participante directamente (`sendPaymentCommand` + `awaitPaymentStatus`). No se modifica `CheckoutFailurePathsSupport` ni `CheckoutPaymentsLedger` (protegidos): se extienden/usan tal cual.

### 6. Observabilidad del circuito sin tocar el proceso hijo

El estado del circuito del JAR hijo no se expone por HTTP. Se observa indirectamente: (a) el resultado observable del checkout (fallo con motivo de pasarela no disponible en pocos segundos y sin más llamadas a la pasarela en el diario) y (b) la línea de log `circuit-breaker paymentGateway state CLOSED -> OPEN` que ya escribe el participante a su fichero de log; se añade un acceso al fichero de log en el participante (editable) para poder asertarla. No se usa `Thread.sleep`: todo con `Awaitility` y límites derivados del ADR.

### 7. Límites de `Awaitility` derivados del ADR

- Latencia: cada cobro se rinde en ~8,4 s (3 × 2,5 s + esperas); se espera el estado incierto con `atMost` 15 s y se aserta que el tiempo transcurrido < 12 s (margen sobre el presupuesto, como en `PaymentGatewayResilienceIT`).
- Corte: apertura tras 5 fallos inmediatos (conexión rechazada); el checkout siguiente a `FAILED` con motivo de pasarela no disponible en segundos (`atMost` el plazo del checkout).
- Recuperación: `wait-duration-in-open-state` 1 s → captura correcta en `atMost` ~5 s.

### 8. "idle in transaction" y lecturas de pedidos

Se añade al participante (editable) un método que cuenta las conexiones `idle in transaction` en `pg_stat_activity` de su base dedicada, reutilizando el `JdbcTemplate` observador que ya tiene. La no degradación de `GET /api/orders/{id}` se aserta con un pedido leíble y una petición HTTP 200 mientras la latencia está activa.

## Reglas de arquitectura

No cambia ninguna dependencia entre módulos: el cambio es solo de código de test en la raíz, que no introduce dependencias de producción nuevas. Las reglas de ArchUnit existentes (anotaciones de Resilience4j solo en adaptadores, IT con sufijo `IT`, inyección por constructor, etc.) siguen aplicando y no se tocan. No se añade ninguna regla de ArchUnit nueva.

## Risks / Trade-offs

- **[El acceso al host de Testcontainers varía entre Linux y Docker Desktop]** → Mitigación: usar el mecanismo estándar de Testcontainers (`withAccessToHost` / `host.docker.internal`), que abstrae ambas; el homelab ejecuta Linux, donde `host-gateway` publica el puerto mapeado. Si el mecanismo concreto no estuviera disponible en la versión de Testcontainers, se escribe la petición a la persona antes de tocar la infraestructura común.
- **[El escenario de latencia registra cargo en el oráculo]** → Esperado: el cobro se envía y la respuesta se retrasa, luego el resultado es incierto ("no lo sé"), no un rechazo. El escenario aserta presupuesto y no-degradación, no "sin cargo".
- **[Apertura del circuito por llamadas lentas en el escenario de latencia]** → Esperado (la llamada lenta cuenta en el circuito); el escenario solo aserta el presupuesto de cada cobro, no que el circuito permanezca cerrado.
- **[Ruido si un test anterior deja el circuito abierto]** → El participante arranca un proceso nuevo por test (circuito fresco) y el `@AfterEach` lo cierra; no se arrastra estado entre tests.

## Migration Plan

No aplica: no hay migración de datos ni despliegue; el cambio es solo de tests.

## Open Questions

Ninguna que afecte a las specs, al enfoque o al desglose de tareas.
