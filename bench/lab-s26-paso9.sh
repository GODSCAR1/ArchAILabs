#!/usr/bin/env bash
# Lab S26 paso 9: de un punto del gráfico a una petición real, para los tres pedidos de la prueba.
# Para cada pedido: traza en Jaeger (árbol de spans), estado final de la SAGA y logs de esa traza en
# Loki ({service_name=~".+"} | trace_id="…"). Deja todo en bench/results/lab26-paso9-<fecha>.md.
#
# Requisitos: stack de compose arriba (jaeger y loki), curl, docker y python3, en el homelab.
# Uso: source ~/.acdc-secrets/compose.env.sh && COMPOSE_DISABLE_ENV_FILE=1 bash bench/lab-s26-paso9.sh \
#        antes=<order-id> durante=<order-id> circuito-abierto=<order-id>
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
LOKI_URL="${LOKI_URL:-http://localhost:3100}"
PY="$(command -v python3 || command -v python)"
REPORT="$ROOT/bench/results/lab26-paso9-$(date +%Y%m%d-%H%M%S).md"
mkdir -p "$(dirname "$REPORT")"
(( $# > 0 )) || { echo "uso: bench/lab-s26-paso9.sh etiqueta=<order-id> ..." >&2; exit 64; }

echo "# Lab S26 paso 9 — trazas y logs de pedidos reales ($(date '+%Y-%m-%d %H:%M'))" > "$REPORT"

for pair in "$@"; do
  label="${pair%%=*}"
  order="${pair#*=}"
  echo
  echo "════════ $label · pedido $order"
  probe_out="$(ORDER_ID="$order" bash bench/lab-s26-trace-probe.sh "$label")"
  echo "$probe_out" | sed -n '2,$p' | grep -v '^▶ Resultados'
  dir="$(echo "$probe_out" | sed -n 's/^▶ Resultados en //p')"
  trace_id="$(grep -o '^traceId [0-9a-f]*' "$dir/spans.txt" | cut -d' ' -f2 || true)"

  saga="$(docker compose exec -T postgres psql -U acdc -d acdc -tA -F ' / ' \
    -c "select state, coalesce(reason, '-') from checkout_saga where order_id = '$order'" || true)"
  echo "SAGA: ${saga:-desconocida}"

  logs=""
  if [[ -n "$trace_id" ]]; then
    logs="$("$PY" - "$LOKI_URL" "$trace_id" <<'PYEOF'
import json, sys, time, urllib.parse, urllib.request
loki, trace = sys.argv[1:3]
end = int(time.time() * 1e9)
params = urllib.parse.urlencode({
    "query": '{service_name=~".+"} | trace_id="%s"' % trace,
    "start": end - 2 * 3600 * 10**9, "end": end, "limit": 200, "direction": "forward"})
try:
    data = json.load(urllib.request.urlopen(f"{loki}/loki/api/v1/query_range?{params}"))
except Exception as error:
    print(f"(Loki no respondió: {error})")
    sys.exit(0)
rows = []
for stream in data.get("data", {}).get("result", []):
    service = stream["stream"].get("service_name", "?")
    level = stream["stream"].get("detected_level") or stream["stream"].get("severity_text", "")
    for ts, line in stream["values"]:
        rows.append((int(ts), service, level, line))
if not rows:
    print("(sin logs con ese trace_id en Loki)")
for ts, service, level, line in sorted(rows):
    stamp = time.strftime("%H:%M:%S", time.localtime(ts / 1e9)) + f".{ts // 10**6 % 1000:03d}"
    print(f"{stamp} {service:<17} {level:<5} {line[:160]}")
PYEOF
)"
  fi
  echo "Logs en Loki con trace_id=$trace_id:"
  echo "${logs:-(sin traza: no hay trace_id que buscar)}" | head -40

  {
    echo
    echo "## $label — pedido \`$order\`"
    echo
    echo "SAGA: \`${saga:-desconocida}\` · traceId \`${trace_id:-—}\`"
    echo
    echo '```text'
    cat "$dir/spans.txt"
    echo '```'
    echo
    echo "Logs en Loki (\`{service_name=~\".+\"} | trace_id=\"${trace_id:-}\"\`):"
    echo
    echo '```text'
    echo "${logs:-(sin traza)}"
    echo '```'
  } >> "$REPORT"
done
echo
echo "▶ Informe en $REPORT"
