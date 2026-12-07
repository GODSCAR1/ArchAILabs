#!/usr/bin/env python3
"""Drill manual aislado del lab S22. Nunca ejecutarlo desde el agente."""

import argparse
import copy
import json
import os
from pathlib import Path
import subprocess
import time
from uuid import UUID


PROJECT = "acdc-s22-restart"
ROOT = Path(__file__).resolve().parents[1]
ENV = dict(os.environ, COMPOSE_DISABLE_ENV_FILE="1")
ENV.pop("COMPOSE_ENV_FILES", None)
BASE = ["docker", "compose", "--project-directory", str(ROOT), "-p", PROJECT]
VERBS = {"version", "config", "up", "ps", "inspect", "kill", "pause", "unpause", "start",
         "exec", "port", "down"}

READY = """
SELECT EXISTS (
  SELECT 1 FROM checkout_saga s JOIN orders o ON o.id = s.order_id
  WHERE s.id = :'saga'::uuid AND s.state = 'CAPTURING_PAYMENT'
    AND o.status = 'PENDING' AND s.deadline > now()
    AND (SELECT count(*) FROM checkout_command_outbox c
         WHERE c.saga_id = s.id AND c.message->>'type' = 'CapturePayment') = 1
    AND EXISTS (SELECT 1 FROM checkout_command_outbox c
                WHERE c.saga_id = s.id AND c.message->>'type' = 'CapturePayment'
                  AND c.published_at IS NOT NULL)
);
"""
PAID = """
SELECT EXISTS (
  SELECT 1 FROM checkout_saga s JOIN orders o ON o.id = s.order_id
  WHERE s.id = :'saga'::uuid AND s.state = 'COMPLETED' AND o.status = 'PAID'
    AND (SELECT count(*) FROM checkout_command_outbox c
         WHERE c.saga_id = s.id AND c.message->>'type' = 'CapturePayment') = 1
    AND NOT EXISTS (SELECT 1 FROM checkout_command_outbox c
                    WHERE c.saga_id = s.id AND c.message->>'type' = 'RefundPayment')
);
"""
CAPTURED = """
SELECT EXISTS (
  SELECT 1 FROM payments.checkout_payment p
  WHERE p.id = :'saga'::uuid AND p.status = 'CAPTURED' AND p.charged
    AND (SELECT count(*) FROM payments.fake_gateway_operation m
         WHERE m.payment_id = p.id AND m.operation = 'CAPTURE') = 1
    AND NOT EXISTS (SELECT 1 FROM payments.fake_gateway_operation m
                    WHERE m.payment_id = p.id AND m.operation = 'REFUND')
    AND (SELECT sum(m.amount) FROM payments.fake_gateway_operation m
         WHERE m.payment_id = p.id AND m.operation = 'CAPTURE') = p.total
    AND NOT EXISTS (SELECT 1 FROM payments.fake_gateway_operation m
                    WHERE m.payment_id = p.id AND m.currency <> p.currency)
    AND EXISTS (SELECT 1 FROM payments.checkout_reply_outbox r
                WHERE r.saga_id = p.id AND r.message->>'type' = 'PaymentCaptured'
                  AND r.published_at IS NOT NULL)
);
"""
STOCK = """
SELECT s.product_id, s.available FROM stock s
JOIN order_lines l ON l.product_id = s.product_id
WHERE l.order_id = :'saga'::uuid ORDER BY s.product_id;
"""
PSQL = """
printf '%s\n' "$1" | PGPASSWORD="$2" psql -X -U "$3" -d acdc -At \
  -v ON_ERROR_STOP=1 -v saga="$4"
"""


def execute(command, data=None, timeout=120):
    result = subprocess.run(command, input=data, text=True, capture_output=True,
                            env=ENV, cwd=ROOT, timeout=timeout, check=False)
    if result.returncode:
        # El config va por stdin y no se imprime: la salida de error de docker no lo contiene.
        verb = next((arg for arg in command[1:] if arg in VERBS), command[0])
        tail = "\n".join(result.stderr.strip().splitlines()[-5:])
        raise SystemExit(f"Fallo del comando operativo ({verb}):\n{tail}")
    return result.stdout.strip()


def derive(original):
    config = copy.deepcopy(original)
    config["name"] = PROJECT
    for category in ("volumes", "networks"):
        for resource in config.get(category, {}).values():
            if resource.get("external"):
                raise ValueError("El drill no admite recursos externos.")
            resource.pop("name", None)
    for service in config["services"].values():
        if service.get("network_mode") == "host" or service.get("privileged"):
            raise ValueError("El drill no admite host network ni privileged.")
        service.pop("container_name", None)
        service.pop("ports", None)
        for mount in service.get("volumes", []):
            if mount["type"] == "bind" and not mount.get("read_only"):
                raise ValueError("El drill no admite binds escribibles.")
    config["services"]["gateway"]["ports"] = [
        {"target": 8080, "published": "0", "host_ip": "127.0.0.1", "protocol": "tcp"}
    ]
    ordering = config["services"]["ordering-service"].setdefault("environment", {})
    settings = json.loads(ordering.get("SPRING_APPLICATION_JSON") or "{}")
    settings["shop.checkout.payment-timeout"] = "PT5M"
    ordering["SPRING_APPLICATION_JSON"] = json.dumps(settings)
    return config


def check_labels(containers):
    for container in containers:
        labels = container["Config"].get("Labels") or {}
        if labels.get("com.docker.compose.project") != PROJECT:
            raise ValueError("Contenedor ajeno al proyecto del drill.")


def self_test():
    original = {"services": {name: {} for name in
                ("gateway", "payments-service", "ordering-service")},
                "volumes": {"data": {"name": "acdc-data"}},
                "networks": {"default": {"name": "acdc-default"}}}
    original["services"]["gateway"].update(
        container_name="acdc-gateway", ports=[{"published": "8000", "target": 8080}])
    result = derive(original)
    assert result["name"] == PROJECT
    assert "container_name" not in result["services"]["gateway"]
    assert result["services"]["gateway"]["ports"][0]["published"] == "0"
    assert result["services"]["gateway"]["ports"][0]["host_ip"] == "127.0.0.1"
    assert result["volumes"]["data"] == {}
    assert result["networks"]["default"] == {}
    assert original["services"]["gateway"]["container_name"] == "acdc-gateway"
    for category in ("volumes", "networks"):
        invalid = copy.deepcopy(original)
        invalid[category]["external-data"] = {"external": True}
        expect_rejection(lambda: derive(invalid))
    invalid = copy.deepcopy(original)
    invalid["services"]["gateway"]["volumes"] = [{"type": "bind", "read_only": False}]
    expect_rejection(lambda: derive(invalid))
    expect_rejection(lambda: check_labels([{"Config": {"Labels": {}}}]))
    check_labels([{"Config": {"Labels": {"com.docker.compose.project": PROJECT}}}])
    print("self-test OK; no se ha invocado Docker")


def expect_rejection(action):
    try:
        action()
    except ValueError:
        return
    raise AssertionError("Se esperaba rechazo antes de mutar recursos.")


class Drill:
    def __init__(self):
        print("compose=" + execute(["docker", "compose", "version", "--short"]))
        original = execute(BASE + ["-f", str(ROOT / "compose.yaml"),
                                   "config", "--format", "json"])
        self.config = json.dumps(derive(json.loads(original)))
        print("project=" + PROJECT)

    def compose(self, *arguments, timeout=120):
        return execute(BASE + ["-f", "-"] + list(arguments), self.config, timeout)

    def containers(self, service=None):
        arguments = ["ps", "-aq"] + ([service] if service else [])
        ids = self.compose(*arguments).split()
        rows = json.loads(execute(["docker", "inspect"] + ids)) if ids else []
        check_labels(rows)
        return rows

    def mutate(self, *arguments, timeout=120):
        self.containers()
        return self.compose(*arguments, timeout=timeout)

    def paused(self):
        rows = self.containers("payments-service")
        if len(rows) != 1:
            raise SystemExit("Se requiere un contenedor de Pagos del drill.")
        return rows[0]["State"]["Paused"]

    def start_ordering(self):
        # docker start del contenedor (etiqueta comprobada), no "compose start": este espera a que
        # todas las dependencias estén sanas y falla si Pagos acaba de salir de una pausa.
        rows = self.containers("ordering-service")
        if len(rows) != 1:
            raise SystemExit("Se requiere un contenedor de Pedidos del drill.")
        if not rows[0]["State"]["Running"]:
            execute(["docker", "start", rows[0]["Id"]])
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            state = self.containers("ordering-service")[0]["State"]
            if state.get("Health", {}).get("Status") == "healthy":
                return
            time.sleep(2)
        raise SystemExit("Pedidos no quedó sano tras arrancarlo.")

    def restore(self):
        if self.paused():
            self.mutate("unpause", "payments-service")
        self.start_ordering()

    def sql(self, query, saga, payments=False):
        owner = "payments" if payments else "ordering"
        script = PSQL.replace('"$2"', '"$PAYMENTS_DB_PASSWORD"' if payments
                              else '"$ORDERING_DB_PASSWORD"')
        return self.compose("exec", "-T", "postgres", "sh", "-c", script,
                            "drill-query", query, "", owner, saga)

    def wait_for(self, query, saga, payments=False, seconds=60):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            if self.sql(query, saga, payments) == "t":
                return
            time.sleep(1)
        raise SystemExit("No se alcanzó la condición esperada dentro del plazo del drill.")

    def run(self, saga):
        if not self.paused():
            raise SystemExit("Ejecuta arm antes del POST; Pagos debe seguir pausado.")
        try:
            self.wait_for(READY, saga)
            stock = self.sql(STOCK, saga)
            if not stock:
                raise SystemExit("La compra debe tener stock observable.")
            print("sagaId=" + saga + " before=CAPTURING_PAYMENT/PENDING capture_commands=1")
            self.mutate("kill", "-s", "SIGKILL", "ordering-service")
            self.mutate("unpause", "payments-service")
            self.wait_for(CAPTURED, saga, payments=True)
            if self.sql(READY, saga) != "t":
                raise SystemExit("El progreso cambió o venció antes del arranque.")
            print("ordering_stopped=true payment_reply_published=true captures=1 refunds=0")
            self.start_ordering()
            self.wait_for(PAID, saga, seconds=180)
            self.wait_for(CAPTURED, saga, payments=True)
            if self.sql(STOCK, saga) != stock:
                raise SystemExit("El reinicio modificó de nuevo el stock.")
            print("after=COMPLETED/PAID capture_commands=1 captures=1 refunds=0")
            print("net_matches_total=true stock_unchanged_after_restart=true")
        finally:
            self.restore()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["up", "arm", "run", "restore", "down"], nargs="?")
    parser.add_argument("saga", nargs="?")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not args.action or (args.action == "run" and not args.saga):
        parser.error("Se requiere acción y run necesita sagaId.")
    saga = str(UUID(args.saga)) if args.saga else None
    drill = Drill()
    if args.action == "up":
        drill.mutate("up", "-d", "--build", "--wait", timeout=600)
        print("gateway=" + drill.compose("port", "gateway", "8080"))
    elif args.action == "arm":
        if not drill.paused():
            drill.mutate("pause", "payments-service")
        print("payments_paused=true; inicia ahora la compra por HTTP y ejecuta run <sagaId>")
    elif args.action == "run":
        drill.run(saga)
    elif args.action == "restore":
        drill.restore()
    else:
        drill.restore()
        drill.mutate("down")


if __name__ == "__main__":
    main()
