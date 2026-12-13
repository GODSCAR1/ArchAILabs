#!/usr/bin/env bash
# Lab S25 pasos 1 y 9: misma carga y mismo fallo. Prepara los fixtures, mide el p99 de la pasarela
# simulada sin fallo, lanza k6 contra el gateway 2 min y separa tres fases:
#   antes   [0 s, 30 s)   sin fallo
#   durante [30 s, 90 s)  30 s de latencia en la pasarela (Toxiproxy)
#   después [90 s, 120 s) latencia retirada: recuperación
# Falla si hay un 429. Deja la tabla por fases en bench/results/<fecha>/tabla.md.
#
# Requisitos: stack de compose arrancado (COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait),
# docker, curl y python3 (o python). Resultados en bench/results/<fecha>/.
# Uso: bash bench/run-resilience.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

GATEWAY_URL="${GATEWAY_URL:-http://localhost:8000}"
# Lab S26 paso 8: misma prueba alargada (DURATION=5m FAULT_START=120 FAULT_END=240). Por defecto, la del S25.
DURATION="${DURATION:-2m}"
FAULT_START="${FAULT_START:-30}"
FAULT_END="${FAULT_END:-90}"
PYTHON="${PYTHON:-$(command -v python3 || command -v python || true)}"
[[ -n "$PYTHON" ]] || { echo "Falta python3/python para leer los JSON de la API" >&2; exit 1; }
for tool in docker curl; do
  command -v "$tool" > /dev/null || { echo "Falta '$tool' en el PATH" >&2; exit 1; }
done
[[ -n "$(docker compose ps -q gateway || true)" ]] || {
  echo "El stack no está arriba: COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait" >&2
  exit 1
}

# El toxic lleva nombre fijo: toxic remove lo busca por nombre (-n), no por tipo.
TOXIC=lab25_latency
remove_toxic() {
  docker compose exec -T toxiproxy /toxiproxy-cli toxic remove -n "$TOXIC" payment_gateway \
    > /dev/null 2>&1 || true
}
# Una ejecución anterior interrumpida puede haber dejado la latencia puesta: se parte siempre sin fallo.
remove_toxic
docker compose exec -T toxiproxy /toxiproxy-cli inspect payment_gateway | grep -q latency && {
  echo "La pasarela tiene un toxic de latencia que no es $TOXIC; quítalo antes de medir:" >&2
  docker compose exec -T toxiproxy /toxiproxy-cli inspect payment_gateway >&2
  exit 1
}

RUN_DIR="$ROOT/bench/results/$(date +%Y%m%d-%H%M%S)"
mkdir -p "$RUN_DIR"
echo "Resultados en $RUN_DIR"

json_field() {
  "$PYTHON" -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"
}

post() {
  local path=$1 body=$2 token=${3:-}
  local headers=(-H 'Content-Type: application/json')
  [[ -n "$token" ]] && headers+=(-H "Authorization: Bearer $token")
  curl -fsS -X POST "$GATEWAY_URL$path" "${headers[@]}" -d "$body"
}

get() {
  curl -fsS "$GATEWAY_URL$1" -H "Authorization: Bearer $2"
}

sql() {
  local statement=$1
  shift
  # Por stdin, no con -c: psql solo sustituye variables (:'id') en lo que lee de la entrada.
  docker compose exec -T postgres psql -U acdc -d acdc -v ON_ERROR_STOP=1 -tA "$@" <<< "$statement"
}

SUFFIX="$(date +%s)-$RANDOM"
PASSWORD="Lab25-$SUFFIX-$(date +%s%N)"
EMAILS=()
TOKENS=()

echo "Registrando usuarios (el registro no tiene rate limit)..."
for i in 1 2 3 4; do
  EMAIL="lab25-checkout-$i-$SUFFIX@example.invalid"
  EMAILS+=("$EMAIL")
  post /api/auth/register "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}" > /dev/null
done
ADMIN_EMAIL="lab25-admin-$SUFFIX@example.invalid"
ADMIN_ID="$(post /api/auth/register "{\"email\":\"$ADMIN_EMAIL\",\"password\":\"$PASSWORD\"}" | json_field id)"
sql "UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;" -v "id=$ADMIN_ID"

# Login: 10/min por IP. Se espacian 7 s para no agotar el bucket antes de empezar la carga.
echo "Login espaciado (>=7 s) para no agotar el rate limit..."
for i in 0 1 2 3; do
  TOKENS[$i]="$(post /api/auth/login "{\"email\":\"${EMAILS[$i]}\",\"password\":\"$PASSWORD\"}" | json_field accessToken)"
  sleep 7
done
ADMIN_TOKEN="$(post /api/auth/login "{\"email\":\"$ADMIN_EMAIL\",\"password\":\"$PASSWORD\"}" | json_field accessToken)"

echo "Creando producto a 10.00 COP y stock..."
PRODUCT_ID="$(post /api/products \
  "{\"name\":\"Lab S25 $SUFFIX\",\"sku\":\"LAB25-$SUFFIX\",\"price\":10}" "$ADMIN_TOKEN" | json_field id)"
sql "INSERT INTO stock(product_id, available, stock_version) VALUES (:'id'::uuid, 10000, 1)
     ON CONFLICT (product_id) DO UPDATE SET available = EXCLUDED.available;" -v "id=$PRODUCT_ID"

ORDER_ID="$(post /api/orders \
  "{\"lines\":[{\"productId\":\"$PRODUCT_ID\",\"quantity\":1}]}" "${TOKENS[3]}" | json_field id)"
for _ in $(seq 1 60); do
  get "/api/orders/$ORDER_ID" "${TOKENS[3]}" > /dev/null 2>&1 && break
  sleep 1
done
get "/api/orders/$ORDER_ID" "${TOKENS[3]}" > /dev/null || {
  echo "El pedido de referencia no aparece en la vista" >&2
  exit 1
}

CHECKOUT_TOKENS="$(IFS=,; echo "${TOKENS[0]},${TOKENS[1]},${TOKENS[2]}")"
NETWORK="$(docker compose ps -q gateway | xargs docker inspect -f '{{range $k, $v := .NetworkSettings.Networks}}{{$k}}{{end}}')"
[[ -n "$NETWORK" ]] || { echo "No pude resolver la red de compose" >&2; exit 1; }

echo "Midiendo la pasarela simulada sin fallo (200 capturas directas por Toxiproxy)..."
docker run --rm --network "$NETWORK" --entrypoint sh curlimages/curl -c '
  for i in $(seq 1 200); do
    curl -s -o /dev/null -w "%{time_total}\n" -X POST http://toxiproxy:9091/payments \
      -H "Content-Type: application/json" -H "Idempotency-Key: capture-p99-$i" \
      -d "{\"amount\":\"10.00\",\"currency\":\"COP\"}"
  done' > "$RUN_DIR/gateway-latency.txt"

SAMPLER_PIDS=()
# Conexiones a PostgreSQL por servicio desde pg_stat_activity (el actuator de métricas exige
# autenticación). "idle in transaction" = conexión retenida con una transacción abierta: la huella
# de llamar a la pasarela dentro de la transacción.
sample_db() {
  local file=$1
  echo "timestamp,payments_busy,payments_idle_in_tx,ordering_busy" > "$file"
  while kill -0 "$K6_PID" 2>/dev/null; do
    local row=""
    row="$(sql "SELECT
        count(*) FILTER (WHERE usename = 'payments' AND state <> 'idle'),
        count(*) FILTER (WHERE usename = 'payments' AND state = 'idle in transaction'),
        count(*) FILTER (WHERE usename = 'ordering' AND state <> 'idle')
      FROM pg_stat_activity WHERE datname = 'acdc';" -F , 2>/dev/null || true)"
    echo "$(date +%s),$row" >> "$file"
    sleep 2
  done
}

# Lag del consumidor de pagos (CONCURRENCY = 1): con la pasarela lenta los cobros se encolan en Kafka.
sample_lag() {
  local file=$1
  echo "timestamp,payments_lag" > "$file"
  while kill -0 "$K6_PID" 2>/dev/null; do
    local lag=""
    lag="$(docker compose exec -T kafka /opt/kafka/bin/kafka-consumer-groups.sh \
      --bootstrap-server kafka:19092 --describe --group payments-checkout 2>/dev/null \
      | awk '$6 ~ /^[0-9]+$/ {sum += $6} END {print sum + 0}' || true)"
    echo "$(date +%s),$lag" >> "$file"
    sleep 5
  done
}

cleanup() {
  remove_toxic
  for pid in "${SAMPLER_PIDS[@]:-}"; do kill "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT

# Paso 9: las llamadas que recibe la pasarela se cuentan en el journal de WireMock; se vacía aquí para
# que solo cuente la prueba (no las 200 capturas del p99).
gateway_admin() {
  docker run --rm --network "$NETWORK" curlimages/curl -fsS -X "$1" \
    "http://payment-gateway-mock:8080/__admin/requests"
}
gateway_admin DELETE > /dev/null

echo "Lanzando k6 ($DURATION) en la red de compose ($NETWORK)..."
# Con el uid del host: el usuario de la imagen de k6 no puede escribir en bench/results/.
docker run --rm --network "$NETWORK" --user "$(id -u):$(id -g)" \
  -v "$ROOT/bench:/bench:ro" -v "$RUN_DIR:/results" \
  -e BASE_URL=http://gateway:8080 \
  -e PRODUCT_ID="$PRODUCT_ID" -e ORDER_ID="$ORDER_ID" \
  -e ORDER_TOKEN="${TOKENS[3]}" -e CHECKOUT_TOKENS="$CHECKOUT_TOKENS" -e DURATION="$DURATION" \
  grafana/k6 run --summary-export /results/summary.json --out csv=/results/raw.csv \
  /bench/k6-resilience.js > "$RUN_DIR/k6.txt" 2>&1 &
K6_PID=$!
echo "start=$(date +%s)" > "$RUN_DIR/phases.txt"

sample_db "$RUN_DIR/db-connections.csv" &
SAMPLER_PIDS+=("$!")
sample_lag "$RUN_DIR/payments-lag.csv" &
SAMPLER_PIDS+=("$!")

sleep "$FAULT_START"
echo "Inyectando 30 s de latencia en la pasarela (fase 'durante', $((FAULT_END - FAULT_START)) s)..."
docker compose exec -T toxiproxy \
  /toxiproxy-cli toxic add -t latency -n "$TOXIC" -a latency=30000 payment_gateway > /dev/null
echo "fault=$(date +%s)" >> "$RUN_DIR/phases.txt"
sleep "$((FAULT_END - FAULT_START))"
echo "Retirando la latencia (fase 'después': recuperación)..."
docker compose exec -T toxiproxy /toxiproxy-cli toxic remove -n "$TOXIC" payment_gateway > /dev/null
echo "recovery=$(date +%s)" >> "$RUN_DIR/phases.txt"

set +e
wait "$K6_PID"
K6_RC=$?
set -e

if [[ -f "$RUN_DIR/summary.json" ]]; then
  if ! "$PYTHON" - "$RUN_DIR/summary.json" <<'PY'
import json
import sys

data = json.load(open(sys.argv[1]))
rate = data.get("metrics", {}).get("rate_limited", {}).get("values", {}).get("rate", 0)
sys.exit(0 if rate == 0 else 1)
PY
  then
    echo "La medición no vale: se observó al menos un 429" >&2
    exit 1
  fi
fi

if [[ "$K6_RC" -ne 0 ]]; then
  echo "k6 falló (código $K6_RC); revisa $RUN_DIR/k6.txt" >&2
  exit 1
fi

# Resultado de cada SAGA creada durante la prueba, cuando ya se ha resuelto (k6 solo sondea 45 s;
# un cobro con 30 s de latencia y su devolución tardan más). Hasta 3 minutos de espera.
START_TS="$(sed -n 's/^start=//p' "$RUN_DIR/phases.txt")"
echo "Esperando a que se resuelvan las SAGA de la prueba (máx. 3 min)..."
for _ in $(seq 1 36); do
  OPEN="$(sql "SELECT count(*) FROM checkout_saga WHERE created_at >= to_timestamp($START_TS)
          AND state NOT IN ('COMPLETED', 'FAILED');")"
  [[ "$OPEN" == "0" ]] && break
  sleep 5
done
sql "SELECT extract(epoch FROM created_at)::bigint, extract(epoch FROM updated_at)::bigint,
            state, coalesce(reason, '')
     FROM checkout_saga WHERE created_at >= to_timestamp($START_TS) ORDER BY created_at;" -F , \
  > "$RUN_DIR/sagas.csv"

gateway_admin GET > "$RUN_DIR/gateway-journal.json"
# Transiciones del circuito paymentGateway (las registra payments-service en su log).
docker compose logs --no-color --timestamps --since "$(date -u -d "@$START_TS" +%Y-%m-%dT%H:%M:%SZ)" \
  payments-service 2>/dev/null | grep "circuit-breaker paymentGateway state" > "$RUN_DIR/circuit.txt" || true

"$PYTHON" "$ROOT/bench/resilience-table.py" "$RUN_DIR" | tee "$RUN_DIR/tabla.md"
echo "Medición terminada: $RUN_DIR"
