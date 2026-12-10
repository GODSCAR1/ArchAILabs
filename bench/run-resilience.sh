#!/usr/bin/env bash
# Lab S25 paso 1: línea base sin protección. Prepara los fixtures, lanza k6 contra el gateway,
# inyecta 30 s de latencia en la pasarela a los 30 s, la retira al terminar y falla si hay un 429.
#
# Requisitos: stack de compose arrancado (COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait),
# docker, curl y python3 (o python). Resultados en bench/results/<fecha>/.
# Uso: bash bench/run-resilience.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

GATEWAY_URL="${GATEWAY_URL:-http://localhost:8000}"
PYTHON="${PYTHON:-$(command -v python3 || command -v python || true)}"
[[ -n "$PYTHON" ]] || { echo "Falta python3/python para leer los JSON de la API" >&2; exit 1; }
for tool in docker curl; do
  command -v "$tool" > /dev/null || { echo "Falta '$tool' en el PATH" >&2; exit 1; }
done
[[ -n "$(docker compose ps -q gateway || true)" ]] || {
  echo "El stack no está arriba: COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait" >&2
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
  docker compose exec -T postgres psql -U acdc -d acdc -v ON_ERROR_STOP=1 -tA "$@" -c "$statement"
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

SAMPLER_PIDS=()
sample_pool() {
  local service=$1 file=$2
  echo "timestamp,active" > "$file"
  while kill -0 "$K6_PID" 2>/dev/null; do
    local value=""
    value="$(docker compose exec -T "$service" \
      curl -fsS http://localhost:8080/actuator/metrics/hikaricp.connections.active 2>/dev/null \
      | "$PYTHON" -c 'import json,sys; print(json.load(sys.stdin)["measurements"][0]["value"])' 2>/dev/null || true)"
    echo "$(date +%s),$value" >> "$file"
    sleep 5
  done
}

cleanup() {
  docker compose exec -T toxiproxy /toxiproxy-cli toxic remove -t latency payment_gateway > /dev/null 2>&1 || true
  for pid in "${SAMPLER_PIDS[@]:-}"; do kill "$pid" 2>/dev/null || true; done
}
trap cleanup EXIT

echo "Lanzando k6 (2 min) en la red de compose ($NETWORK)..."
docker run --rm --network "$NETWORK" \
  -v "$ROOT/bench:/bench:ro" -v "$RUN_DIR:/results" \
  -e BASE_URL=http://gateway:8080 \
  -e PRODUCT_ID="$PRODUCT_ID" -e ORDER_ID="$ORDER_ID" \
  -e ORDER_TOKEN="${TOKENS[3]}" -e CHECKOUT_TOKENS="$CHECKOUT_TOKENS" \
  grafana/k6 run --summary-export /results/summary.json \
  /bench/k6-resilience.js > "$RUN_DIR/k6.txt" 2>&1 &
K6_PID=$!

sample_pool payments-service "$RUN_DIR/hikari-payments-service.csv" &
SAMPLER_PIDS+=("$!")
sample_pool ordering-service "$RUN_DIR/hikari-ordering-service.csv" &
SAMPLER_PIDS+=("$!")

sleep 30
echo "Inyectando 30 s de latencia en la pasarela..."
docker compose exec -T toxiproxy \
  /toxiproxy-cli toxic add -t latency -a latency=30000 payment_gateway > /dev/null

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

echo "Línea base terminada: $RUN_DIR"
