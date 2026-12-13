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

| Pregunta | Respuesta | Gráfico que lo muestra |
|---|---|---|
| ¿Cuándo empezó el problema y cuándo terminó? | | |
| ¿Qué endpoints se vieron afectados y cuáles no? | | |
| ¿Cuánto tardó en abrirse el circuito? | | |
| ¿Cuántos reintentos hubo y sirvieron de algo? | | |
| ¿Se saturó el pool de conexiones? | | |
| ¿Cuántos pedidos por minuto se dejaron de pagar? | | |
| ¿Se dispararon las alertas? ¿Con cuánto retraso? | | |

Captura del panel durante el incidente: `docs/evidencias/lab-s26-panel-incidente.png`.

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
