# Lab S26 — Observabilidad de extremo a extremo

Registro del laboratorio (enunciado: `docs/lab-s26-enunciado.md`). Métricas en Prometheus, panel
`Shop · overview` en Grafana, alertas con runbook (`docs/runbooks/`), trazas en Jaeger y logs en Loki,
todo provisionado desde `observability/`.

## Cómo levantarlo (homelab)

Todo desde `master-acdc` (no desde otro worktree: el stack es el de esta carpeta en el homelab).

1. Una sola vez, la contraseña de Grafana, generada en el propio homelab:
   `ssh homelab 'grep -q GRAFANA_ADMIN_PASSWORD ~/.acdc-secrets/compose.env.sh || echo "export GRAFANA_ADMIN_PASSWORD=\"$(openssl rand -base64 18 | tr -d /+=)\"" >> ~/.acdc-secrets/compose.env.sh'`
2. Liberar memoria, empaquetar los cuatro proyectos (los Dockerfile copian los JAR de `target/`) y levantar:
   `bash scripts/clean-test-containers.sh --all` y
   `bash scripts/remote-run.sh 'for d in . catalog-service payments-service gateway; do (cd $d && ./mvnw -q -DskipTests package) || exit 1; done && source ~/.acdc-secrets/compose.env.sh && COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait'`.
   En un arranque en frío con todo a la vez, catalog-service puede caer por el `connect-timeout` de 200 ms
   de Redis (homelab saturado); basta repetir `docker compose up -d --wait`.
3. Túnel desde el PC (se queda sin salida mientras está abierto):
   `ssh -N -L 3000:localhost:3000 -L 9090:localhost:9090 -L 16686:localhost:16686 -L 3100:localhost:3100 homelab`
4. Comprobar: `http://localhost:9090/targets` (los cuatro destinos `UP`), `http://localhost:3000`
   (usuario `admin`; carpeta *Shop* con el panel; fuentes Prometheus, Jaeger y Loki),
   `http://localhost:16686` (Jaeger) y `curl http://localhost:3100/ready` (Loki).
5. Provisionado: `docker compose rm -sf grafana && docker volume rm "$(docker volume ls -q | grep grafana-data)"
   && docker compose up -d grafana`. El panel tiene que volver a aparecer solo.

Cualquier `docker compose` en el homelab necesita antes `source ~/.acdc-secrets/compose.env.sh` y
`COMPOSE_DISABLE_ENV_FILE=1`; para leer logs sin eso, `docker logs <contenedor>`. Jaeger 2.x solo sirve la
API v3 (`/api/v3/...`). Memoria: Prometheus, Grafana, Jaeger y Loki suman ~1–1,5 GB; antes de un `--full`,
`docker compose down`; `ACDC_MIN_FREE_MEMORY_MB` no se baja.

## Paso 8 — El incidente

Panel proyectado con refresco de 5 s y rango *Last 15 minutes*. Misma carga que en el S25, alargada a
5 minutos, con la latencia de 30 s en la pasarela del minuto 2 al 4:

```bash
ssh homelab 'cd ~/acdc/master-acdc && source ~/.acdc-secrets/compose.env.sh && export COMPOSE_DISABLE_ENV_FILE=1 && DURATION=5m FAULT_START=120 FAULT_END=240 bash bench/run-resilience.sh'
```

Por `ssh` directo y no por `remote-run`: `remote-run` resetea el worktree remoto al empezar y rompería un
script que ya está corriendo.

`bench/results/<fecha>/phases.txt` guarda los instantes de inicio, fallo y recuperación, para medir
el retraso de las alertas.

Ejecución del 2026-12-13 (`bench/results/20261213-204859`): carga de ~20:50 a ~20:55; latencia de
30 s en la pasarela de ~20:52:00 a ~20:54:00 (minutos 2 y 4 de la carga). Respuestas leídas solo del panel (rango fijo de 20:48:30 a
20:57, sin refresco); la tabla de `run-resilience.sh` solo se usó después para contrastar.

| Pregunta | Respuesta | Gráfico que lo muestra |
|---|---|---|
| ¿Cuándo empezó el problema y cuándo terminó? | La p95 de payments-service → pasarela salta de milisegundos a ~2,1 s a las **20:52:05** y vuelve a las **20:54:20**. Se queda en ~2,1 s y no en 30 s porque corta el timeout del cliente (ADR 0023). | *Llamadas salientes: latencia p95* |
| ¿Qué endpoints se vieron afectados y cuáles no? | **Ningún endpoint síncrono**: en ordering-service la tasa de 5xx se queda en 0 % y p50/p95/p99 no cambian (el pico de 300 ms de las 20:50 es el arranque de la carga); `GET /api/orders/{id}` mantiene su throughput. Lo afectado es el cobro asíncrono: la llamada saliente de payments y la duración del checkout (p95 de 4 s a 14 s y después 30 s, el `payment-timeout`). | *RED · ordering-service*, *Latencia p95 por endpoint*, *Duración del checkout (p95)* |
| ¿Cuánto tardó en abrirse el circuito? | Unos **15 s**: `paymentGateway · open` aparece a las 20:52:20. Alterna con `half_open` cada ~20 s mientras dura el fallo y se cierra a las ~20:53:55. | *Estado de los circuit breakers* |
| ¿Cuántos reintentos hubo y sirvieron de algo? | En la ventana: ~6 `failed_with_retry`, ~18,5 `failed_without_retry` (sobre todo llamadas cortadas por el circuito) y **0 `successful_with_retry`**. **No sirvieron**: con la pasarela lenta ningún reintento llegó a tiempo; lo que protegió fue el circuito. | *Reintentos*, *Reintentos en el rango visible* |
| ¿Se saturó el pool de conexiones? | **No**: 0 % máximo en los dos pools (la llamada a la pasarela ya no retiene una transacción abierta desde el S25). Con un scrape de 15 s un uso de milisegundos no se ve; `run-resilience.sh` vio como mucho 1 conexión. | *Uso del pool de conexiones* |
| ¿Cuántos pedidos por minuto se dejaron de pagar? | De **~16/min a 0** entre las 20:52:15 y las 20:54:00 (unos 30 pedidos en los dos minutos). Motivos: `PAYMENT_GATEWAY_UNAVAILABLE` (pico 5,3/min, circuito abierto) y después `PAYMENT_TIMEOUT` (pico 7/min, llega 30 s tarde). Tras retirar el fallo vuelve a ~13/min. | *Pedidos pagados por minuto*, *Pagos rechazados por motivo* |
| ¿Se dispararon las alertas? ¿Con cuánto retraso? | `CheckoutErrorRateHigh`: pending a las 20:52:00 y **firing de 20:54:00 a 20:54:45**, ~2 min después del inicio, cuando la pasarela ya se recuperaba (su `for: 2m` y el timeout de 30 s del cobro). `PaymentGatewayCircuitOpen`: **nunca pasó a firing**, solo tramos de pending. **Hallazgo:** su expresión miraba `state="open"` y cada `half_open` reiniciaba el `for`. Corregida a `state=~"open|half_open"` (lleva 1 min sin cerrarse), con un test de `promtool` que reproduce la alternancia del incidente y falla con la regla antigua. | *Alertas de Prometheus* |

Otros datos del panel: retraso de los consumidores de Kafka 0 (el scrape de 15 s no ve el lag máximo de 3
que midió `run-resilience.sh`) y hasta 7 eventos pendientes en el outbox durante el fallo.

Contraste con `run-resilience.sh`: circuito abierto a los 15 s del fallo (136 s), cerrado a los 252 s;
SAGA durante el fallo 1 `COMPLETED`, 6 `FAILED/PAYMENT_GATEWAY_UNAVAILABLE` y 6 `FAILED/PAYMENT_TIMEOUT`;
0 `idle in transaction`; recuperación en 5 s.

Capturas del panel durante el incidente: `docs/evidencias/lab-s26-panel-negocio-red.png`, `lab-s26-panel-endpoints-dependencias.png`, `lab-s26-panel-salientes-recursos.png` y `lab-s26-panel-alertas.png`. La serie `PaymentGatewayCircuitOpen · pending` aislada (dos tramos de 15 s y 45 s cortados por `half_open`, sin `firing`): `lab-s26-alerta-circuito-solo-pending.png`.

## Paso 9 — De un punto del gráfico a una petición real

En este repo el pago es asíncrono (SAGA, ADR 0021): `POST /api/orders` responde 202 y el cobro termina
después, así que no hay un 503 síncrono del pago. La petición se sigue por su `order.id` (etiqueta del
span de pago). Herramientas: `bench/lab-s26-trace-probe.sh` (crea un pedido real por el gateway y saca su
árbol de spans de Jaeger, API v3) y `bench/lab-s26-paso9.sh` (traza, estado de la SAGA y logs de la traza
en Loki para varios pedidos; informe en `bench/results/lab26-paso9-*.md`).

| Traza | Qué demuestra |
|---|---|
| **Pago correcto anterior al fallo** — pedido `39dc0b51…`, traceId `65dde217…`, 99 spans, SAGA `COMPLETED` | Una sola traza cruza HTTP (gateway → ordering → catalog, 202 en 43 ms), el outbox (el relay restaura el padre a los 585 ms) y Kafka (reserva de stock, `payment capture` con su `http post` de 12,5 ms a la pasarela, respuesta, factura y las proyecciones de ordering y catalog), unos 3,6 s de punta a punta. |
| **Pago durante el fallo, circuito cerrado** — pedido `a778591b…`, traceId `20706f3d…`, SAGA `COMPENSATION_STUCK / PAYMENT_TIMEOUT` | `payment capture` dura 6,7 s y contiene **tres intentos `http post` de ~2 s, los tres marcados `ERROR`**: el retry, cortado por el timeout del cliente (no los 30 s de la pasarela). El cobro queda incierto, la SAGA intenta devolverlo y la devolución también choca con la pasarela lenta: queda en `COMPENSATION_STUCK`, el estado previsto para que soporte lo reintente (`POST /api/orders/{id}/checkout/compensation-retry`). |
| **Pago con el circuito abierto** — pedido `9603f1ae…`, traceId `a78995c3…`, SAGA `FAILED / PAYMENT_GATEWAY_UNAVAILABLE` | `payment capture` dura **4 ms** y **no tiene ningún `http post`**: el circuito rechaza sin llamar a la pasarela y la SAGA falla rápido, sin cargo. |

**Logs ↔ trazas (Grafana, sin salir de la herramienta).** Los logs llegan a Loki por OTLP con `trace_id`
y `span_id` como metadatos estructurados (en una hora: 84 líneas de payments-service y 23 de
ordering-service con `trace_id`). Desde Explore → Loki, `{service_name=~".+"} |= "a778591b…"` encuentra
los `WARN Refund for saga … left pending: the payment gateway call failed` y el botón *Ver traza* abre en
Jaeger la traza de esa devolución: raíz `ordering-service · task checkoutTimeout`, outbox y Kafka hasta
payments-service y un `http post` de 2 s en error con la misma `ResourceAccessException` del log
(`docs/evidencias/lab-s26-log-a-traza.png`). El plugin de Jaeger de Grafana funciona con Jaeger 2.23 aunque
este ya solo sirve la API v3.

**Hallazgo — el cobro no escribe logs en su traza.** Las tres trazas del pedido no tienen ninguna línea en
Loki: ni la captura con sus intentos fallidos ni el rechazo por circuito abierto registran nada; los
únicos logs del pedido son los de las devoluciones y la compensación, que lanza el job de timeouts en
trazas nuevas (decisión del change `distributed-tracing`: una operación autónoma no hereda la petición
original). Deuda: un log `WARN` con `order.id` al fallar un intento de captura, al quedar la captura
incierta y al rechazar por circuito abierto, para que la traza del pedido y sus logs cuenten la misma
historia.

## Triaje de la capa 2

Semgrep (`spring-actuator-dangerous-endpoints-enabled`) marca la exposición `health,prometheus` en las
properties de ordering, catalog y payments. Clasificado como **falso positivo** por la persona
(2026-12-13): el lab exige el scrape de `/actuator/prometheus`; Actuator solo vive en el puerto de
gestión 8081, que el compose no publica, y `prometheusOnManagementPort` solo deja pasar prometheus
anónimo por ese puerto (por el principal, 404; `ServiceMetricsContractIT` y las matrices de seguridad
lo comprueban). Supresión con `nosemgrep` justificada en cada fichero y registrada en
`scripts/security-suppressions.txt`. Alternativas descartadas: métricas por OTLP (rompe el scrape, los
destinos `UP` y la alerta `ServiceDown`) y pasar las properties a YAML (esquiva la regla sin cambiar el
riesgo).
