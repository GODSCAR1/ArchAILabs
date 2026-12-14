#!/usr/bin/env bash
# Lab S26 paso 9: un pago real por el gateway y su traza en Jaeger.
# Crea un pedido, espera a que termine, imprime la respuesta y busca en Jaeger la traza por la
# etiqueta order.id: árbol de spans con servicio, operación, duración y error. Guarda todo en
# bench/results/lab26-probe-<fecha>-<etiqueta>/ para pegarlo en docs/lab-s26.md.
#
# Requisitos: stack de compose arriba (con jaeger), curl, docker y python3, en la misma máquina.
# Uso: bash bench/lab-s26-trace-probe.sh <etiqueta>   (p. ej. antes, durante, circuito-abierto)
#      ORDER_ID=<id> bash bench/lab-s26-trace-probe.sh <etiqueta>   (solo la traza de un pedido ya creado)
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

if [[ -n "${ORDER_ID:-}" ]]; then
  echo "▶ Solo la traza del pedido existente $ORDER_ID"
else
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
fi

# Jaeger 2.x solo sirve la API v3 (/api/v3). Se buscan las trazas recientes de payments-service y se
# elige la que lleva order.id = el pedido (la etiqueta la pone el span de pago); después se pide la
# traza completa.
sleep 5
# Los relays programados abren una traza en cada pasada: sin filtro, las más recientes son ruido.
FROM="$(date -u -d '-60 min' +%Y-%m-%dT%H:%M:%SZ)"
TO="$(date -u -d '+1 min' +%Y-%m-%dT%H:%M:%SZ)"
curl -fsS -G "$JAEGER_URL/api/v3/traces" \
  --data-urlencode "query.service_name=payments-service" \
  --data-urlencode "query.attributes[order.id]=$ORDER_ID" \
  --data-urlencode "query.start_time_min=$FROM" \
  --data-urlencode "query.start_time_max=$TO" \
  --data-urlencode "query.search_depth=20" > "$OUT/search.json" || true
if ! grep -q "$ORDER_ID" "$OUT/search.json" 2>/dev/null; then
  curl -fsS -G "$JAEGER_URL/api/v3/traces" \
    --data-urlencode "query.service_name=payments-service" \
    --data-urlencode "query.operation_name=payment capture" \
    --data-urlencode "query.start_time_min=$FROM" \
    --data-urlencode "query.start_time_max=$TO" \
    --data-urlencode "query.search_depth=1000" > "$OUT/search.json"
fi
"$PY" - "$OUT/search.json" "$ORDER_ID" "$JAEGER_URL" "$OUT" <<'PYEOF' | tee "$OUT/spans.txt"
import base64, json, sys, urllib.request

def chunks(text):
    decoder, i, text = json.JSONDecoder(), 0, text.strip()
    while i < len(text):
        obj, end = decoder.raw_decode(text, i)
        yield obj
        i = end
        while i < len(text) and text[i].isspace():
            i += 1

def spans_of(text):
    for chunk in chunks(text):
        for rs in chunk.get("result", chunk).get("resourceSpans", []):
            attrs = {a["key"]: a["value"] for a in rs.get("resource", {}).get("attributes", [])}
            service = attrs.get("service.name", {}).get("stringValue", "?")
            for ss in rs.get("scopeSpans", []):
                for span in ss.get("spans", []):
                    yield service, span

def hexid(value):
    if len(value) in (16, 32) and all(c in "0123456789abcdefABCDEF" for c in value):
        return value.lower()
    return base64.b64decode(value).hex()

def attr(span, key):
    for a in span.get("attributes", []):
        if a["key"] == key:
            return next(iter(a["value"].values()), None)
    return None

search, order_id, jaeger, out = sys.argv[1:5]
trace_id = next((hexid(s["traceId"]) for _, s in spans_of(open(search).read())
                 if attr(s, "order.id") == order_id), None)
if trace_id is None:
    print("Sin traza con order.id=" + order_id + " en la última hora de payments-service")
    sys.exit(0)
full = urllib.request.urlopen(f"{jaeger}/api/v3/traces/{trace_id}").read().decode()
open(f"{out}/trace.json", "w").write(full)
spans = sorted(spans_of(full), key=lambda x: int(x[1]["startTimeUnixNano"]))
t0 = int(spans[0][1]["startTimeUnixNano"])
print(f"traceId {trace_id} · {len(spans)} spans · servicios: {sorted({s for s, _ in spans})}")
for service, s in spans:
    start = (int(s["startTimeUnixNano"]) - t0) / 1e6
    took = (int(s["endTimeUnixNano"]) - int(s["startTimeUnixNano"])) / 1e6
    code = s.get("status", {}).get("code")
    error = " ERROR" if code in (2, "STATUS_CODE_ERROR") else ""
    print(f"+{start:9.1f} ms {took:9.1f} ms  {service:<17} {s['name']}{error}")
PYEOF
echo "▶ Resultados en $OUT"
