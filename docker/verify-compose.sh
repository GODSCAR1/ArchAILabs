#!/usr/bin/env bash
set -euo pipefail
export COMPOSE_DISABLE_ENV_FILE=1
docker compose up -d --build --wait --wait-timeout 300

python - <<'PY'
import json
import subprocess

config = json.loads(subprocess.check_output(
    ["docker", "compose", "config", "--format", "json"], text=True
))
services = config["services"]
expected = {
    "postgres": set(), "mongo": set(), "redis-ordering": set(), "redis-catalog": set(),
    "catalog-service": {"mongo", "redis-catalog"}, "payments-service": {"postgres"},
    "ordering-service": {"postgres", "redis-ordering", "mongo", "catalog-service", "payments-service"},
    "gateway": {"ordering-service", "catalog-service", "payments-service"},
}
assert set(services) == set(expected), "servicios inesperados"
for name, dependencies in expected.items():
    service = services[name]
    actual = service.get("depends_on", {})
    assert set(actual) == dependencies, f"dependencias incorrectas: {name}"
    assert all(d["condition"] == "service_healthy" for d in actual.values()), name
    ports = service.get("ports", [])
    if name == "gateway":
        assert len(ports) == 1 and str(ports[0]["published"]) == "8000" and ports[0]["target"] == 8080
    else:
        assert not ports, f"puerto publicado: {name}"
    container = subprocess.check_output(
        ["docker", "compose", "ps", "-q", name], text=True
    ).strip()
    assert container, f"contenedor ausente: {name}"
    health = subprocess.check_output(
        ["docker", "inspect", "--format", "{{.State.Health.Status}}", container], text=True
    ).strip()
    assert health == "healthy", f"servicio no saludable: {name}"
print("Servicios, dependencias y puertos: OK")
PY

python - <<'PY'
import json
import secrets
import subprocess
import time
import urllib.error
import urllib.request
import uuid


def request(method, path, expected, body=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request("http://localhost:8000" + path, data, headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=15) as response:
            status, content = response.status, response.read()
    except urllib.error.HTTPError as error:
        raise AssertionError(f"{method} {path.split('?')[0]}: HTTP {error.code}, esperado {expected}") from None
    assert status == expected, f"{method} {path.split('?')[0]}: HTTP {status}, esperado {expected}"
    return json.loads(content) if content else {}


def sql(statement, **variables):
    command = ["docker", "compose", "exec", "-T", "postgres", "psql",
               "-U", "acdc", "-d", "acdc", "-v", "ON_ERROR_STOP=1", "-tA"]
    for key, value in variables.items():
        command.extend(["-v", f"{key}={value}"])
    result = subprocess.run(command, input=statement, text=True, capture_output=True)
    if result.returncode:
        raise AssertionError("Falló una comprobación PostgreSQL")
    return result.stdout.strip()


page = request("GET", "/api/products", 200)
assert isinstance(page["content"], list) and "totalElements" in page
suffix = uuid.uuid4().hex
password = secrets.token_urlsafe(24)
admin_email = "compose-admin-" + suffix + "@example.invalid"
customer_email = "compose-customer-" + suffix + "@example.invalid"
admin = request("POST", "/api/auth/register", 201, {"email": admin_email, "password": password})["id"]
customer = request("POST", "/api/auth/register", 201, {"email": customer_email, "password": password})["id"]
sql("UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;", id=admin)
try:
    admin_token = request("POST", "/api/auth/login", 200,
                          {"email": admin_email, "password": password})["accessToken"]
    product = request("POST", "/api/products", 201,
                      {"name": "Compose fixture " + suffix, "sku": "COMPOSE-" + suffix, "price": 100},
                      admin_token)["id"]
finally:
    sql("UPDATE user_account SET roles = ARRAY['CUSTOMER'] WHERE id = :'id'::uuid;", id=admin)
sql("INSERT INTO stock(product_id, available) VALUES (:'id'::uuid, 5);", id=product)
customer_token = request("POST", "/api/auth/login", 200,
                         {"email": customer_email, "password": password})["accessToken"]
order = request("POST", "/api/orders", 201,
                {"lines": [{"productId": product, "quantity": 2}]}, customer_token)["id"]
paid = request("POST", f"/api/orders/{order}/confirmation", 200, token=customer_token)
assert paid["status"] == "PAID"
# Lab S21 (ADR 0018): la lectura sale de la vista, con consistencia eventual; se espera a que converja.
deadline = time.monotonic() + 60
while True:
    try:
        if request("GET", f"/api/orders/{order}", 200, token=customer_token)["status"] == "PAID":
            break
    except AssertionError:
        pass
    if time.monotonic() >= deadline:
        raise AssertionError("La vista del pedido no convergió a PAID")
    time.sleep(1)
assert sql("SELECT available FROM stock WHERE product_id = :'id'::uuid;", id=product) == "3"
assert sql("SELECT count(*) FROM payments.authorizations WHERE subject = :'customer' "
           "AND idempotency_key = :'key' AND result = 'AUTHORIZED';",
           customer=customer, key="order-" + order + "-0") == "1"
deadline = time.monotonic() + 150
while True:
    page = request("GET", "/api/products?text=" + suffix, 200)
    if any(item["id"] == product and item["stock"] == 3 for item in page["content"]):
        break
    if time.monotonic() >= deadline:
        raise AssertionError("La proyección de stock no convergió")
    time.sleep(3)
print("Registro, login, pedido PAID, reserva, autorización y proyección: OK")
PY

docker compose up -d --wait --wait-timeout 300
