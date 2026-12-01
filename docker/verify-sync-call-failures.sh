#!/usr/bin/env bash
set -euo pipefail
export COMPOSE_DISABLE_ENV_FILE=1

python - <<'PY'
import datetime
import json
import os
import secrets
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

BASE = "http://localhost:8000"
TYPE = "https://api.master-acdc.dev/problems/catalog-unavailable"


def compose(*args):
    return subprocess.check_output(["docker", "compose", *args], text=True, timeout=90).strip()


def container(service):
    result = compose("ps", "-q", service)
    assert result, f"Contenedor ausente: {service}"
    return result


def inspect(identifier, expression):
    return subprocess.check_output(
        ["docker", "inspect", "--format", expression, identifier], text=True, timeout=15
    ).strip()


def health(service):
    return inspect(container(service), "{{.State.Health.Status}}")


def wait_healthy(service, timeout=180):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if health(service) == "healthy":
            return
        time.sleep(2)
    raise AssertionError(f"{service} no recuperó el estado healthy")


def request(method, path, expected, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(BASE + path, data, headers, method=method)
    try:
        response = urllib.request.urlopen(req, timeout=15)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        status = response.status
        raw = response.read()
        retry_after = response.headers.get("Retry-After")
    assert status == expected, f"{method} {path.split('?')[0]}: HTTP {status}, esperado {expected}"
    return (json.loads(raw) if raw else {}), retry_after


def sql(statement, **variables):
    command = ["docker", "compose", "exec", "-T", "postgres", "psql",
               "-U", "acdc", "-d", "acdc", "-v", "ON_ERROR_STOP=1", "-tA"]
    for key, value in variables.items():
        command.extend(["-v", f"{key}={value}"])
    result = subprocess.run(command, input=statement, text=True, capture_output=True, timeout=30)
    assert result.returncode == 0, "Falló una comprobación PostgreSQL"
    return result.stdout.strip()


def stock(product):
    return sql("SELECT available FROM stock WHERE product_id = :'id'::uuid;", id=product)


def create_product(name, admin_token):
    return request("POST", "/api/products", 201,
                   {"name": name, "sku": name, "price": 100}, admin_token)[0]["id"]


def create_order(product, customer_token):
    order = request("POST", "/api/orders", 201,
                    {"lines": [{"productId": product, "quantity": 2}]}, customer_token)[0]
    assert order["status"] == "PENDING" and "customerId" not in order
    return order["id"]


def await_failed_job(since):
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        logs = compose("logs", "--no-color", "--since", since, "ordering-service")
        if ("StockReconciliationJob.synchronizeStock" in logs
                and ("Stock publication failed" in logs or "ResourceAccessException" in logs)):
            return
        time.sleep(3)
    raise AssertionError("No se observó una pasada fallida de reconciliación")


def await_projection(suffix, expected):
    deadline = time.monotonic() + 150
    while time.monotonic() < deadline:
        page, _ = request("GET", "/api/products?text=" + suffix, 200)
        observed = {item["id"]: item["stock"] for item in page["content"]}
        if all(observed.get(product) == amount for product, amount in expected.items()):
            return
        time.sleep(3)
    raise AssertionError("La proyección de stock no convergió")


for service in ("postgres", "mongo", "redis-ordering", "redis-catalog", "catalog-service",
                "payments-service", "ordering-service", "gateway"):
    assert health(service) == "healthy", f"Servicio no saludable: {service}"
ordering = container("ordering-service")
restarts = inspect(ordering, "{{.RestartCount}}")
suffix = uuid.uuid4().hex
password = secrets.token_urlsafe(24)
admin_email = "sync-admin-" + suffix + "@example.invalid"
customer_email = "sync-customer-" + suffix + "@example.invalid"
admin = request("POST", "/api/auth/register", 201,
                {"email": admin_email, "password": password})[0]["id"]
customer = request("POST", "/api/auth/register", 201,
                   {"email": customer_email, "password": password})[0]["id"]
sql("UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;", id=admin)
try:
    admin_token = request("POST", "/api/auth/login", 200,
                          {"email": admin_email, "password": password})[0]["accessToken"]
    product = create_product("SYNC-" + suffix, admin_token)
    control = create_product("SYNC-CONTROL-" + suffix, admin_token)
finally:
    sql("UPDATE user_account SET roles = ARRAY['CUSTOMER'] WHERE id = :'id'::uuid;", id=admin)
sql("INSERT INTO stock(product_id, available) VALUES (:'id'::uuid, 5);", id=product)
sql("INSERT INTO stock(product_id, available) VALUES (:'id'::uuid, 5);", id=control)
customer_token = request("POST", "/api/auth/login", 200,
                         {"email": customer_email, "password": password})[0]["accessToken"]
order = create_order(product, customer_token)
assert stock(product) == "3"
await_projection(suffix, {product: 3, control: 5})

stopped = False
try:
    since = datetime.datetime.now(datetime.timezone.utc).isoformat()
    stopped = True
    compose("stop", "catalog-service")
    if os.environ.get("ACDC_TEST_ABORT_AFTER_STOP") == "1":
        raise AssertionError("Fallo controlado tras detener catálogo")
    problem, retry_after = request("POST", f"/api/orders/{order}/confirmation", 503,
                                   token=customer_token)
    assert problem["type"] == TYPE and retry_after == "1"
    assert sql("SELECT status || ':' || payment_attempt || ':' || (payment_amount IS NULL) "
               "FROM orders WHERE id = :'id'::uuid;", id=order) == "PENDING:0:true"
    assert stock(product) == "3"
    await_failed_job(since)
    second_order = create_order(product, customer_token)
    detail, _ = request("GET", f"/api/orders/{second_order}", 200, token=customer_token)
    listing, _ = request("GET", "/api/orders?status=PENDING", 200, token=customer_token)
    assert detail["status"] == "PENDING" and any(item["id"] == second_order for item in listing)
    assert stock(product) == "1"
    assert container("ordering-service") == ordering and health("ordering-service") == "healthy"
    assert inspect(ordering, "{{.RestartCount}}") == restarts
    sql("UPDATE stock SET available = 9 WHERE product_id = :'id'::uuid;", id=control)
    compose("start", "catalog-service")
    wait_healthy("catalog-service")
    paid, _ = request("POST", f"/api/orders/{order}/confirmation", 200, token=customer_token)
    assert paid["status"] == "PAID" and stock(product) == "1"
    assert sql("SELECT count(*) FROM payments.authorizations WHERE subject = :'customer' "
               "AND idempotency_key = :'key' AND result = 'AUTHORIZED';",
               customer=customer, key="order-" + order + "-0") == "1"
    await_projection(suffix, {product: 1, control: 9})
    print("Crear pedido con catálogo caído: OK")
    print("Consultar pedidos con catálogo caído: OK")
    print("Catálogo caído se recupera sin reiniciar pedidos: OK")
    print("Reconciliación fallida y recuperación de producto de control: OK")
    print("Fixtures persistentes de laboratorio: " + suffix)
finally:
    if stopped:
        original_failure = sys.exc_info()[0] is not None
        try:
            compose("start", "catalog-service")
            wait_healthy("catalog-service")
        except (AssertionError, subprocess.SubprocessError):
            print("ERROR: no se pudo restaurar catálogo")
            if not original_failure:
                raise
PY
