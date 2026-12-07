#!/usr/bin/env python3
"""Simulacro completo del reinicio del orquestador (lab S22, change 6a), de principio a fin.

Se ejecuta en el homelab a través de remote-run, que mantiene el candado del worktree durante todo
el simulacro (ningún otro remote-run puede reiniciar la copia mientras tanto):

  bash scripts/remote-run.sh './mvnw -B -q package -DskipTests && \
    ./mvnw -f catalog-service/pom.xml -B -q package -DskipTests && \
    ./mvnw -f payments-service/pom.xml -B -q package -DskipTests && \
    ./mvnw -f gateway/pom.xml -B -q package -DskipTests && \
    python3 scripts/checkout-restart-drill.py'

Usa verify-checkout-restart.py (derivado aislado acdc-s22-restart, comprobación de etiquetas, sin
prune ni down -v). No lee ~/.acdc-secrets ni toca el stack acdc-* existente: genera credenciales
desechables propias en ~/.acdc-drill la primera vez y las reutiliza (el volumen de Postgres del
drill se inicializa con ellas). No imprime contraseñas, tokens ni cuerpos HTTP.
"""

import argparse
import importlib.util
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
from urllib.request import Request, urlopen
from uuid import UUID

ROOT = Path(__file__).resolve().parents[1]
STATE = Path.home() / ".acdc-drill"
UNITS = 2
PRICE = 100
INITIAL_STOCK = 10


def prepare_environment():
    """Credenciales desechables del drill, generadas una vez y reutilizadas."""
    STATE.mkdir(mode=0o700, exist_ok=True)
    if STATE.stat().st_mode & 0o077:
        sys.exit(f"{STATE} es accesible por otros usuarios: ejecuta chmod 700 {STATE} y repite.")
    env_file = STATE / "env.json"
    if not env_file.exists():
        values = {
            "POSTGRES_PASSWORD": secrets.token_urlsafe(24),
            "ORDERING_DB_PASSWORD": secrets.token_urlsafe(24),
            "PAYMENTS_DB_PASSWORD": secrets.token_urlsafe(24),
            "SHOP_OPS_USER": "drill-ops",
            "SHOP_OPS_PASSWORD_HASH": "{noop}" + secrets.token_urlsafe(24),
        }
        env_file.write_text(json.dumps(values), encoding="utf-8")
        os.chmod(env_file, 0o600)
    key = STATE / "jwt-private-key.pem"
    if not key.exists():
        subprocess.run(
            ["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048",
             "-out", str(key)],
            check=True, capture_output=True)
    # Clave de pruebas desechable: legible por el usuario del contenedor que la monta.
    os.chmod(key, 0o644)
    os.environ.update(json.loads(env_file.read_text(encoding="utf-8")))
    os.environ["SHOP_JWT_PRIVATE_KEY"] = str(key)


def load_drill_module():
    path = ROOT / "scripts" / "verify-checkout-restart.py"
    spec = importlib.util.spec_from_file_location("verify_checkout_restart", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class Api:
    def __init__(self, base_url):
        self.base_url = base_url

    def post(self, path, payload, expected, bearer=None):
        headers = {"Content-Type": "application/json"}
        if bearer is not None:
            headers["Authorization"] = "Bearer " + bearer
        request = Request(self.base_url + path, json.dumps(payload).encode(), headers,
                          method="POST")
        with urlopen(request, timeout=15) as response:
            if response.status != expected:
                raise SystemExit(f"{path}: HTTP {response.status}, se esperaba {expected}")
            return json.load(response), response.headers


def fixtures(drill, api):
    """Cliente con permiso de catálogo, producto a 100 y 10 unidades, solo en el drill."""
    email = "restart-" + secrets.token_hex(12) + "@example.invalid"
    password = secrets.token_urlsafe(32) + "aA1!"
    registered, _ = api.post("/api/auth/register",
                             {"email": email, "password": password, "name": "Cliente drill"}, 201)
    account = str(UUID(registered["id"]))
    changed = drill.sql("""
UPDATE user_account SET roles = ARRAY['CUSTOMER', 'CATALOG_MANAGER']
WHERE id = :'saga'::uuid RETURNING id;
""", account)
    if changed.splitlines()[0] != account:
        raise SystemExit("No se pudo preparar el rol de la cuenta del drill.")
    login, _ = api.post("/api/auth/login", {"email": email, "password": password}, 200)
    bearer = login["accessToken"]
    created, _ = api.post("/api/products",
                          {"name": "Producto drill", "sku": "RESTART-" + secrets.token_hex(6),
                           "price": PRICE}, 201, bearer)
    product = str(UUID(created["id"]))
    # SQL fijo (sin formatear): el saldo inicial es la constante INITIAL_STOCK = 10.
    inserted = drill.sql("""
INSERT INTO stock (product_id, available, stock_version)
VALUES (:'saga'::uuid, 10, 1) RETURNING available;
""", product)
    if inserted.splitlines()[0] != str(INITIAL_STOCK):
        raise SystemExit("No se pudo preparar el stock del drill.")
    print(f"fixtures=ok product_price={PRICE} stock_initial={INITIAL_STOCK}")
    return bearer, product


def main():
    parser = argparse.ArgumentParser(description=__doc__,
                                     formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--keep", action="store_true",
                        help="no ejecutar down al terminar (para inspeccionar el drill)")
    parser.add_argument("--down", action="store_true",
                        help="solo retirar los contenedores del drill (conserva volúmenes)")
    args = parser.parse_args()

    prepare_environment()
    module = load_drill_module()  # después de preparar el entorno: el módulo lo copia al importarse
    module.self_test()
    drill = module.Drill()
    if args.down:
        drill.restore()
        drill.mutate("down")
        print("down=ok (volúmenes del drill conservados)")
        return
    finished = False
    try:
        drill.mutate("up", "-d", "--build", "--wait", timeout=900)
        binding = drill.compose("port", "gateway", "8080")
        api = Api("http://127.0.0.1:" + binding.rsplit(":", 1)[1])
        print("gateway=127.0.0.1:" + binding.rsplit(":", 1)[1])
        bearer, product = fixtures(drill, api)

        if not drill.paused():
            drill.mutate("pause", "payments-service")
        print("payments_paused=true")
        order, headers = api.post("/api/orders",
                                  {"lines": [{"productId": product, "quantity": UNITS}]}, 202,
                                  bearer)
        del bearer
        saga = str(UUID(order["id"]))
        if (order["status"] != "PENDING" or headers["Location"] != "/api/orders/" + saga
                or headers["ETag"] != '"1"'):
            raise SystemExit("La creación no respondió 202 PENDING con Location y ETag.")
        print("sagaId=" + saga + " http=202 status=PENDING etag=\"1\"")

        drill.run(saga)

        final_stock = drill.sql(module.STOCK, saga).split("|")[-1]
        fixed = drill.sql(
            "SELECT total, currency FROM checkout_saga WHERE id = :'saga'::uuid;", saga)
        expected_stock = str(INITIAL_STOCK - UNITS)
        expected_total = f"{PRICE * UNITS}.00|COP"
        if final_stock != expected_stock or fixed != expected_total:
            raise SystemExit(f"Saldo o importe inesperados: stock={final_stock} total={fixed}")
        print(f"stock_initial={INITIAL_STOCK} quantity={UNITS} stock_final={final_stock} "
              f"fixed_total={fixed.replace('|', ' ')}")
        print("RESULTADO: simulacro de reinicio superado")
        finished = True
    finally:
        if not finished:
            print("RESULTADO: simulacro FALLIDO; se restauran los servicios del drill",
                  file=sys.stderr)
            drill.restore()
        if args.keep or not finished:
            print("Contenedores del drill conservados; retíralos con: "
                  "bash scripts/remote-run.sh 'python3 scripts/checkout-restart-drill.py --down'")
        else:
            drill.restore()
            drill.mutate("down")
            print("down=ok (volúmenes del drill conservados)")


if __name__ == "__main__":
    main()
