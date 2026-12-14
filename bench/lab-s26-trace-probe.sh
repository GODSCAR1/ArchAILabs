#!/usr/bin/env bash
# Lab S26 paso 9: un pago real por el gateway y su traza en Jaeger.
# Crea un pedido, espera a que termine, imprime la respuesta y busca en Jaeger la traza por la
# etiqueta order.id: árbol de spans con servicio, operación, duración y error. Guarda todo en
# bench/results/lab26-probe-<fecha>-<etiqueta>/ para pegarlo en docs/lab-s26.md.
#
# Requisitos: stack de compose arriba (con jaeger), curl, docker y python3, en la misma máquina.
# Uso: bash bench/lab-s26-trace-probe.sh <etiqueta>   (p. ej. antes, durante, circuito-abierto)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
LABEL="${1:?uso: bench/lab-s26-trace-probe.sh <etiqueta>}"
GATEWAY_URL="${GATEWAY_URL:-http://localhost:8000}"
JAEGER_URL="${JAEGER_URL:-http://localhost:16686}"
PY="$(command -v python3 || command -v python)"
OUT="$ROOT/bench/results/lab26-probe-$(date +%Y%m%d-%H%M%S)-$LABEL"
mkdir -p "$OUT"

field() { "$PY" -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }
post() {
  local path=$1 body=$2 token=${3:-}
  local headers=(-H 'Content-Type: application/json')
  [[ -n "$token" ]] && headers+=(-H "Authorization: Bearer $token")
  curl -fsS -X POST "$GATEWAY_URL$path" "${headers[@]}" -d "$body"
}
sql() {
  docker compose exec -T postgres psql -U acdc -d acdc -v ON_ERROR_STOP=1 -tA "${@:2}" <<< "$1"
}

SUFFIX="$(date +%s)-$RANDOM"
PASSWORD="Lab26-$SUFFIX-$(date +%s%N)"
CUSTOMER="lab26-probe-$SUFFIX@example.invalid"
ADMIN="lab26-admin-$SUFFIX@example.invalid"
post /api/auth/register "{\"email\":\"$CUSTOMER\",\"password\":\"$PASSWORD\"}" > /dev/null
ADMIN_ID="$(post /api/auth/register "{\"email\":\"$ADMIN\",\"password\":\"$PASSWORD\"}" | field id)"
sql "UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;" -v "id=$ADMIN_ID"
TOKEN="$(post /api/auth/login "{\"email\":\"$CUSTOMER\",\"password\":\"$PASSWORD\"}" | field accessToken)"
ADMIN_TOKEN="$(post /api/auth/login "{\"email\":\"$ADMIN\",\"password\":\"$PASSWORD\"}" | field accessToken)"

PRODUCT_ID="$(post /api/products \
  "{\"name\":\"Lab S26 $SUFFIX\",\"sku\":\"LAB26-$SUFFIX\",\"price\":10}" "$ADMIN_TOKEN" | field id)"
sql "INSERT INTO stock(product_id, available, stock_version) VALUES (:'id'::uuid, 100, 1)
     ON CONFLICT (product_id) DO UPDATE SET available = EXCLUDED.available;" -v "id=$PRODUCT_ID"

echo "▶ POST /api/orders ($LABEL)"
curl -sS -i -X POST "$GATEWAY_URL/api/orders" -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" \
  -d "{\"lines\":[{\"productId\":\"$PRODUCT_ID\",\"quantity\":1}]}" | tee "$OUT/post.txt"
echo
ORDER_ID="$(sed -n '/^\r\{0,1\}$/,$p' "$OUT/post.txt" | tail -1 | field id)"

STATUS=PENDING
for _ in $(seq 1 60); do
  sleep 2
  BODY="$(curl -fsS "$GATEWAY_URL/api/orders/$ORDER_ID" -H "Authorization: Bearer $TOKEN" || true)"
  [[ -n "$BODY" ]] && STATUS="$(field status <<< "$BODY")"
  [[ "$STATUS" =~ ^(PAID|REJECTED|CANCELLED|REFUNDED)$ ]] && break
done
echo "$BODY" > "$OUT/order.json"
echo "▶ Pedido $ORDER_ID → $STATUS"

# Jaeger: la traza del pago, buscada por la etiqueta order.id (la pone el span de pago de Pagos).
sleep 5
TAGS="$("$PY" -c 'import json,sys,urllib.parse; print(urllib.parse.quote(json.dumps({"order.id": sys.argv[1]})))' "$ORDER_ID")"
curl -fsS "$JAEGER_URL/api/traces?service=payments-service&tags=$TAGS&limit=1&lookback=1h" \
  > "$OUT/jaeger.json"
"$PY" - "$OUT/jaeger.json" <<'PYEOF' | tee "$OUT/spans.txt"
import json, sys
data = json.load(open(sys.argv[1])).get("data", [])
if not data:
    print("Sin traza en Jaeger para ese order.id (¿muestreo o exportación OTLP?)")
    sys.exit(0)
trace = data[0]
procs = {k: v["serviceName"] for k, v in trace["processes"].items()}
spans = sorted(trace["spans"], key=lambda s: s["startTime"])
start = spans[0]["startTime"]
print(f"traceId {trace['traceID']} · {len(spans)} spans · servicios: {sorted(set(procs.values()))}")
for s in spans:
    tags = {t["key"]: t["value"] for t in s.get("tags", [])}
    error = " ERROR" if tags.get("error") in (True, "true") or tags.get("otel.status_code") == "ERROR" else ""
    print(f"+{(s['startTime'] - start) / 1000:9.1f} ms {s['duration'] / 1000:9.1f} ms  "
          f"{procs[s['processID']]:<17} {s['operationName']}{error}")
PYEOF
echo "▶ Resultados en $OUT"
