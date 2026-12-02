#!/usr/bin/env bash
# Lab S21 paso 8: cinco comandos de pedidos por el gateway, SIN leer las vistas (sirve con las proyecciones paradas).
# Prepara un cliente y un producto con stock, y ejecuta: crear A, confirmar A, crear B, cancelar B, crear C.
set -euo pipefail
export COMPOSE_DISABLE_ENV_FILE=1
python - <<'PY'
import json, secrets, subprocess, urllib.error, urllib.request, uuid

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
        raise AssertionError(f"{method} {path}: HTTP {error.code}, esperado {expected}") from None
    assert status == expected, f"{method} {path}: HTTP {status}, esperado {expected}"
    return json.loads(content) if content else {}

def sql(statement, **variables):
    command = ["docker", "compose", "exec", "-T", "postgres", "psql", "-U", "acdc", "-d", "acdc",
               "-v", "ON_ERROR_STOP=1", "-tA"]
    for key, value in variables.items():
        command.extend(["-v", f"{key}={value}"])
    result = subprocess.run(command, input=statement, text=True, capture_output=True)
    if result.returncode:
        raise AssertionError("Falló una sentencia PostgreSQL")
    return result.stdout.strip()

suffix = uuid.uuid4().hex
password = secrets.token_urlsafe(24)
admin_email, customer_email = f"s21-admin-{suffix}@example.invalid", f"s21-customer-{suffix}@example.invalid"
admin = request("POST", "/api/auth/register", 201, {"email": admin_email, "password": password})["id"]
request("POST", "/api/auth/register", 201, {"email": customer_email, "password": password})
sql("UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = :'id'::uuid;", id=admin)
try:
    admin_token = request("POST", "/api/auth/login", 200, {"email": admin_email, "password": password})["accessToken"]
    product = request("POST", "/api/products", 201,
                      {"name": "S21 " + suffix, "sku": "S21-" + suffix, "price": 100}, admin_token)["id"]
finally:
    sql("UPDATE user_account SET roles = ARRAY['CUSTOMER'] WHERE id = :'id'::uuid;", id=admin)
sql("INSERT INTO stock(product_id, available) VALUES (:'id'::uuid, 10);", id=product)
token = request("POST", "/api/auth/login", 200, {"email": customer_email, "password": password})["accessToken"]
line = {"lines": [{"productId": product, "quantity": 1}]}
a = request("POST", "/api/orders", 201, line, token)["id"]                       # 1
request("POST", f"/api/orders/{a}/confirmation", 200, token=token)               # 2
b = request("POST", "/api/orders", 201, line, token)["id"]                       # 3
request("POST", f"/api/orders/{b}/cancellation", 200, token=token)               # 4
c = request("POST", "/api/orders", 201, line, token)["id"]                       # 5
print("Cinco comandos OK. Pedidos:", "A(PAID)=" + a, "B(CANCELLED)=" + b, "C(PENDING)=" + c)
PY
