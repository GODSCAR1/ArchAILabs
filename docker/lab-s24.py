#!/usr/bin/env python3
"""Lab S24, pasos 7, 8 y 9: comandos contra el stack de compose a través del gateway (localhost:8000).

Uso (desde la raíz del repo, con las variables de ~/.acdc-secrets/compose.env.sh cargadas):
  python docker/lab-s24.py preparar            cliente y dos productos con stock (guarda el estado)
  python docker/lab-s24.py pedidos             mezcla: 3 confirmados, 2 cancelados y 1 pendiente
  python docker/lab-s24.py pendientes N        crea N pedidos PENDING y guarda sus ids
  python docker/lab-s24.py cancelar            cancela los pedidos PENDING guardados (no necesita catalog-service)
  python docker/lab-s24.py exportar FICHERO    product_sales_view ordenada (appliedEvents ordenado) en target/lab-s24/
  python docker/lab-s24.py lag GRUPO           lag total del grupo (catalog-service, catalog-service-stock, ...)
  python docker/lab-s24.py esperar GRUPO       espera a lag 0 y dice cuánto tardó
  python docker/lab-s24.py resetear GRUPO TOPIC   mueve el grupo al principio del topic (el consumidor debe estar parado)
  python docker/lab-s24.py outbox              últimas filas de outbox_event (tipo, versión, publicado)
  python docker/lab-s24.py mas-vendidos        GET /api/products/best-sellers por el gateway
  python docker/lab-s24.py ficha               stock de la ficha (gateway) frente al saldo y la versión de Inventario
  python docker/lab-s24.py exportar-vista COLECCION FICHERO   vista de ordering (order_details, order_summaries,
                                               daily_sales...) ordenada, con history ordenado, en target/lab-s24/
  python docker/lab-s24.py vaciar-vista COLECCION              borra los documentos de una vista de ordering
  python docker/lab-s24.py fuentes             filas de outbox_event en el topic (message) y fuera de él (pasada legada)
"""
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

GATEWAY = "http://localhost:8000"
STATE = Path("target/lab-s24/state.json")
os.environ["COMPOSE_DISABLE_ENV_FILE"] = "1"
os.environ["MSYS_NO_PATHCONV"] = "1"  # Git Bash: que no traduzca /opt/kafka/... a rutas de Windows


def request(method, path, expected, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(GATEWAY + path, data, headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as response:
            status, content = response.status, response.read()
    except urllib.error.HTTPError as error:
        raise SystemExit(f"{method} {path}: HTTP {error.code}, esperado {expected}: {error.read()[:300]!r}")
    if status != expected:
        raise SystemExit(f"{method} {path}: HTTP {status}, esperado {expected}")
    return json.loads(content) if content else {}


def compose(*args, stdin=None):
    result = subprocess.run(["docker", "compose", *args], input=stdin, text=True, capture_output=True)
    if result.returncode:
        raise SystemExit(f"docker compose {' '.join(args[:3])}… falló:\n{result.stderr[-800:]}")
    return result.stdout


def sql(statement, **variables):
    command = ["exec", "-T", "postgres", "psql", "-U", "acdc", "-d", "acdc", "-v", "ON_ERROR_STOP=1", "-tA"]
    for key, value in variables.items():
        command += ["-v", f"{key}={value}"]
    return compose(*command, stdin=statement).strip()


def mongo(script):
    return compose("exec", "-T", "mongo", "mongosh", "--quiet", "acdc", "--eval", script).strip()


def kafka_groups(*args):
    return compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-consumer-groups.sh",
                   "--bootstrap-server", "kafka:19092", *args)


def load():
    if not STATE.exists():
        raise SystemExit("Falta el estado: ejecuta primero 'preparar'.")
    return json.loads(STATE.read_text())


def save(state):
    STATE.parent.mkdir(parents=True, exist_ok=True)
    STATE.write_text(json.dumps(state, indent=2))


def token(state):
    return request("POST", "/api/auth/login", 200,
                   {"email": state["customer"], "password": state["password"]})["accessToken"]


def preparar():
    suffix = uuid.uuid4().hex[:10]
    password = secrets.token_urlsafe(24)
    admin_email = f"s24-admin-{suffix}@example.invalid"
    customer_email = f"s24-customer-{suffix}@example.invalid"
    admin = request("POST", "/api/auth/register", 201, {"email": admin_email, "password": password})["id"]
    request("POST", "/api/auth/register", 201, {"email": customer_email, "password": password})
    sql("UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;", id=admin)
    products = []
    try:
        admin_token = request("POST", "/api/auth/login", 200,
                              {"email": admin_email, "password": password})["accessToken"]
        for letter in ("A", "B"):
            products.append(request("POST", "/api/products", 201,
                                     {"name": f"S24 {letter} {suffix}", "sku": f"S24-{letter}-{suffix}",
                                      "price": 100}, admin_token)["id"])
    finally:
        sql("UPDATE user_account SET roles = ARRAY['CUSTOMER'] WHERE id = :'id'::uuid;", id=admin)
    for product in products:
        sql("INSERT INTO stock(product_id, available) VALUES (:'id'::uuid, 50);", id=product)
    save({"customer": customer_email, "password": password, "products": products, "pending": []})
    print("Cliente y productos listos:", ", ".join(products))


def crear(state, tok, quantity_a=1, quantity_b=0):
    lines = [{"productId": state["products"][0], "quantity": quantity_a}]
    if quantity_b:
        lines.append({"productId": state["products"][1], "quantity": quantity_b})
    return request("POST", "/api/orders", 201, {"lines": lines}, tok)["id"]


def pedidos():
    state = load()
    tok = token(state)
    resumen = []
    for i in range(3):
        order = crear(state, tok, 1 + i, 1)
        request("POST", f"/api/orders/{order}/confirmation", 200, token=tok)
        resumen.append("PAID")
    for i in range(2):
        order = crear(state, tok, 2, 1)
        request("POST", f"/api/orders/{order}/cancellation", 200, token=tok)
        resumen.append("CANCELLED")
    crear(state, tok, 1, 2)
    resumen.append("PENDING")
    print("Pedidos creados:", ", ".join(resumen))


def pendientes(n):
    state = load()
    tok = token(state)
    state["pending"] = [crear(state, tok, 1, 1) for _ in range(n)]
    save(state)
    print(f"{n} pedidos PENDING guardados:", ", ".join(state["pending"]))


def cancelar():
    state = load()
    if not state["pending"]:
        raise SystemExit("No hay pedidos pendientes guardados: ejecuta 'pendientes N'.")
    tok = token(state)
    for order in state["pending"]:
        started = time.monotonic()
        request("POST", f"/api/orders/{order}/cancellation", 200, token=tok)
        print(f"  {order} cancelado en {int((time.monotonic() - started) * 1000)} ms")
    state["pending"] = []
    save(state)


def exportar(name):
    out = mongo(
        "print(EJSON.stringify(db.product_sales_view.find().sort({_id: 1}).toArray()"
        ".map(d => Object.assign(d, {appliedEvents: (d.appliedEvents || []).map(String).sort()})),"
        " null, 2))")
    path = Path("target/lab-s24") / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(out + "\n")
    print(f"{path}: {len(json.loads(out))} documentos")


def ordering_mongo(script):
    return compose("exec", "-T", "mongo", "mongosh", "--quiet", "ordering", "--eval", script).strip()


def exportar_vista(collection, name):
    # history se acumula con $addToSet: tras una reconstrucción el orden de llegada cambia, el conjunto no.
    out = ordering_mongo(
        f"print(EJSON.stringify(db.getCollection('{collection}').find().sort({{_id: 1}}).toArray()"
        ".map(d => d.history ? Object.assign(d, {history: d.history.slice().sort((a, b) =>"
        " EJSON.stringify(a) < EJSON.stringify(b) ? -1 : 1)}) : d), null, 2))")
    path = Path("target/lab-s24") / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(out + "\n")
    print(f"{path}: {len(json.loads(out))} documentos de {collection}")


def vaciar_vista(collection):
    print(ordering_mongo(f"printjson(db.getCollection('{collection}').deleteMany({{}}))"))


def fuentes():
    print(sql("SELECT 'en el topic: ' || count(*) FILTER (WHERE message IS NOT NULL)"
              " || ' | pasada legada (message nulo): ' || count(*) FILTER (WHERE message IS NULL)"
              " || ' | pedidos: ' || count(DISTINCT aggregate_id) FROM outbox_event;"))


def lag_total(group):
    out = kafka_groups("--describe", "--group", group)
    total, rows = 0, 0
    for line in out.splitlines():
        parts = line.split()
        if len(parts) >= 6 and parts[0] == group and parts[5].isdigit():
            total += int(parts[5])
            rows += 1
    return total, rows, out


def lag(group):
    total, rows, out = lag_total(group)
    print(out.strip())
    print(f"Lag total de {group}: {total} ({rows} particiones con offsets)")


def esperar(group, timeout=300):
    started = time.monotonic()
    while time.monotonic() - started < timeout:
        try:
            total, rows, _ = lag_total(group)
        except SystemExit:
            total, rows = -1, 0
        if rows and total == 0:
            print(f"Lag 0 en {group} tras {time.monotonic() - started:.1f} s")
            return
        time.sleep(2)
    raise SystemExit(f"{group} no llegó a lag 0 en {timeout} s")


def resetear(group, topic):
    print(kafka_groups("--group", group, "--topic", topic, "--reset-offsets", "--to-earliest", "--execute").strip())


def outbox():
    print(sql("SELECT id, event_type, aggregate_version, published_at IS NOT NULL AS publicado "
              "FROM outbox_event ORDER BY id DESC LIMIT 8;"))


def mas_vendidos():
    state = load()
    print(json.dumps(request("GET", "/api/products/best-sellers", 200, token=token(state)), indent=2))


def ficha():
    state = load()
    for product in state["products"]:
        sku = mongo(f"print(db.catalog_products.findOne({{_id: UUID('{product}')}}).sku)")
        detail = request("GET", f"/api/products/{sku}", 200)
        row = sql("SELECT available || '|' || stock_version FROM stock WHERE product_id = :'id'::uuid;", id=product)
        available, version = row.split("|")
        mark = "OK" if int(available) == detail.get("stock") else "DISTINTO"
        print(f"{product}: ficha stock={detail.get('stock')} | inventario available={available} "
              f"stock_version={version} -> {mark}")


COMMANDS = {
    "preparar": lambda a: preparar(),
    "pedidos": lambda a: pedidos(),
    "pendientes": lambda a: pendientes(int(a[0]) if a else 3),
    "cancelar": lambda a: cancelar(),
    "exportar": lambda a: exportar(a[0]),
    "lag": lambda a: lag(a[0]),
    "esperar": lambda a: esperar(a[0]),
    "resetear": lambda a: resetear(a[0], a[1]),
    "outbox": lambda a: outbox(),
    "mas-vendidos": lambda a: mas_vendidos(),
    "ficha": lambda a: ficha(),
    "exportar-vista": lambda a: exportar_vista(a[0], a[1]),
    "vaciar-vista": lambda a: vaciar_vista(a[0]),
    "fuentes": lambda a: fuentes(),
}

if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] not in COMMANDS:
        raise SystemExit(__doc__)
    COMMANDS[sys.argv[1]](sys.argv[2:])
