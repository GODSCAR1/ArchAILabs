#!/usr/bin/env python3
"""Lab S26: valida el panel provisionado de Grafana (verify-quality.sh --full).

- El JSON parsea y tiene uid fijo (shop-overview).
- Cada fuente de datos que usa el panel existe con ese uid en datasources.yaml (si no, el panel
  provisionado aparece vacío).
- Cada gráfico tiene unidad (el enunciado pide unidades en todos los ejes) y al menos una consulta.
- Están las filas Negocio, RED, Dependencias y Recursos, y la variable application.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DASH = ROOT / "observability/grafana/dashboards/shop-overview.json"
DATASOURCES = ROOT / "observability/grafana/provisioning/datasources/datasources.yaml"


def fail(msg):
    print(f"AC/DC: {msg}", file=sys.stderr)
    sys.exit(1)


try:
    dash = json.loads(DASH.read_text(encoding="utf-8"))
except (OSError, json.JSONDecodeError) as e:
    fail(f"{DASH.relative_to(ROOT)} no es JSON válido: {e}")

if dash.get("uid") != "shop-overview":
    fail("el panel debe tener uid 'shop-overview' (los enlaces y el provisionado dependen de él).")

provisioned = set(re.findall(r"^\s*uid:\s*(\S+)\s*$", DATASOURCES.read_text(encoding="utf-8"), re.M))


def uids(node):
    if isinstance(node, dict):
        ds = node.get("datasource")
        if isinstance(ds, dict) and "uid" in ds:
            yield ds["uid"]
        for v in node.values():
            yield from uids(v)
    elif isinstance(node, list):
        for v in node:
            yield from uids(v)


missing = sorted({u for u in uids(dash) if not u.startswith("$")} - provisioned)
if missing:
    fail(f"el panel usa fuentes de datos sin provisionar ({', '.join(missing)}). Usa los uid fijos de "
         "datasources.yaml (prometheus, loki, jaeger) al exportar el JSON.")

panels = dash.get("panels", [])
rows = [p.get("title", "") for p in panels if p.get("type") == "row"]
for needed in ("Negocio", "RED", "Dependencias", "Recursos"):
    if not any(r.startswith(needed) for r in rows):
        fail(f"falta la fila '{needed}' en el panel.")

for p in panels:
    if p.get("type") == "row":
        continue
    title = p.get("title", "<sin título>")
    if not p.get("fieldConfig", {}).get("defaults", {}).get("unit"):
        fail(f"el gráfico '{title}' no tiene unidad: pon la unidad del eje (s, reqps, percentunit…).")
    if not any(t.get("expr") for t in p.get("targets", [])):
        fail(f"el gráfico '{title}' no tiene ninguna consulta.")

variables = [v.get("name") for v in dash.get("templating", {}).get("list", [])]
if "application" not in variables:
    fail("falta la variable 'application' del panel.")

print(f"  panel shop-overview: {len(panels) - len(rows)} gráficos en {len(rows)} filas, fuentes {sorted(provisioned)}")
