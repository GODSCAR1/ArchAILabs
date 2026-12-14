# Lab S26 — Observabilidad de extremo a extremo

Registro del laboratorio (enunciado: `docs/lab-s26-enunciado.md`). Métricas en Prometheus, panel
`Shop · overview` en Grafana, alertas con runbook (`docs/runbooks/`), trazas en Jaeger y logs en Loki,
todo provisionado desde `observability/`.

## Cómo levantarlo (homelab)

1. Una sola vez, añadir a `~/.acdc-secrets/compose.env.sh` (en el PC y en el homelab):
   `export GRAFANA_ADMIN_PASSWORD='<una contraseña>'`.
2. Empaquetar los cuatro proyectos y arrancar el stack (los Dockerfile copian los JAR de `target/`):
   `source ~/.acdc-secrets/compose.env.sh && COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait`
3. Las interfaces solo escuchan en el loopback del homelab. Desde el PC, túnel SSH:
   `ssh -N -L 3000:localhost:3000 -L 9090:localhost:9090 -L 16686:localhost:16686 -L 3100:localhost:3100 homelab-ts`
4. Comprobar: `http://localhost:9090/targets` (los cuatro destinos `UP`), `http://localhost:3000`
   (usuario `admin`; carpeta *Shop* con el panel y fuentes Prometheus, Jaeger y Loki),
   `http://localhost:16686` (Jaeger) y `curl http://localhost:3100/ready` (Loki).
5. Provisionado: `docker compose rm -sf grafana && docker volume rm "$(docker volume ls -q | grep grafana-data)"
   && docker compose up -d grafana`. El panel tiene que volver a aparecer solo.

Memoria: Prometheus, Grafana, Jaeger y Loki suman alrededor de 1–1,5 GB. Antes de un `--full`, parar
el stack (`docker compose down`); `ACDC_MIN_FREE_MEMORY_MB` no se baja.

## Paso 8 — El incidente

Panel proyectado con refresco de 5 s y rango *Last 15 minutes*. Misma carga que en el S25, alargada a
5 minutos, con la latencia de 30 s en la pasarela del minuto 2 al 4:

```bash
DURATION=5m FAULT_START=120 FAULT_END=240 bash bench/run-resilience.sh
```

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

En este repo el pago es asíncrono (SAGA, ADR 0021): `POST /api/orders` responde 202 y el cobro falla
después. Por eso la petición se sigue por su `order.id`: no hay un 503 síncrono del pago.

1. **Durante el fallo:** crear un pedido con curl (`POST /api/orders`), guardar la respuesta y, cuando
   termine, `GET /api/orders/{id}` (`FAILED` con su motivo). En Jaeger, buscar por la etiqueta
   `order.id=<id>`: anotar el árbol de spans, cuántos intentos contra la pasarela, cuánto duró cada
   uno y dónde está marcado el error.
2. **Logs:** Grafana → Explore → Loki: `{service_name=~".+"} | trace_id="<traceId>"`. Tienen que
   contar la misma historia que la traza. Probar los dos botones: *Ver traza* y logs del span.
3. **Con el circuito abierto:** otro pedido. La traza no debe tener ninguna llamada a la pasarela, y
   el cobro tiene que responder en milisegundos.
4. **Antes del fallo:** por `order.id`, la traza de un pago correcto con el consumo del evento en
   Kafka.
5. **Error síncrono:** un 500 provocado devuelve `traceId` en el `ProblemDetail` (test del paso 7).

Los `ProblemDetail` propios y los del dispatch de error llevan la extensión `traceId` (32 hex) del
span de servidor. Los emisores de seguridad y las respuestas funcionales del gateway la añaden al
construir el problema; el proxy reenvía intacto el problema remoto, incluido su `traceId`.

| Traza | Qué demuestra |
|---|---|
| Pago durante el fallo | |
| Pago con el circuito abierto | |
| Pago correcto anterior al fallo | |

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
