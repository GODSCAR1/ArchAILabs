# Tasks

Propuesta aprobada y apply autorizado para las tareas 1, 3.1 y 4. Las tareas 2.1, 2.2 y 3.2 quedan a cargo de PERSONA. Las suites se ejecutan secuencialmente en el homelab; no lanzar Testcontainers ni el drill en este PC.

## 1. Aceptación automática y recuperación del contexto

- [x] 1.1 Añadir `src/test/java/com/codeja/master_acdc/ordering/CheckoutOrchestratorRestartIT.java` heredando de `CheckoutHttpSupport`, sin configuración Spring propia. Implementar `should_complete_without_another_capture_when_orchestrator_listeners_restart` con `@DisplayName("Reinicio de listeners completa la compra con una única solicitud de captura")`: POST 202, CAPTURING_PAYMENT, captura publicada, stop del registro, respuesta Kafka con ACK, estado PENDING mientras está parado, start en `finally`, espera COMPLETED/PAID y aserciones de la identidad de captura, importe, stock y confirmación única descritas en design. Verificación: ejecutar `CheckoutOrchestratorRestartIT` con el comando focalizado de abajo; el nombre debe coincidir literalmente con el único escenario ADDED.
- [x] 1.2 En el mismo IT, ejercitar el helper de interrupción con un `AssertionError` esperado (`should_restart_listeners_when_interrupted_body_fails`) y comprobar recuperación de todos los listeners y sus asignaciones. El `try` precede al stop; nunca se drena lag mientras están parados. Sin supresiones, reflexión ni `Thread.sleep`. Verificación: ambos métodos de `CheckoutOrchestratorRestartIT` pasan y `CheckoutCompletedIT,CheckoutRepliesIT,CheckoutHttpPaymentContractIT` pasan en la misma ejecución, sin nuevo contexto ni contaminación.
- [x] 1.3 Añadir a `docs/lab-s22.md` la sección «Reinicio del orquestador (change 6a)», distinguiendo lo que demuestra el IT de la idempotencia de Pagos y del drill pendiente; actualizar solo las frases que presentaban todo el reinicio como trabajo futuro. Mantener 6b y paso 9 fuera de alcance. Verificación: el IT de 1.1 respalda todas las afirmaciones de recuperación automática y los `@DisplayName` existentes de `PaymentCheckoutCaptureIT`/`PaymentCheckoutRestartIT` respaldan las afirmaciones sobre Pagos; no anunciar evidencia manual aún.

Comando focalizado:

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOrchestratorRestartIT,CheckoutCompletedIT,CheckoutRepliesIT,CheckoutHttpPaymentContractIT -Dspotbugs.skip -Dpmd.skip'
```

## 2. PERSONA — script de drill en zona protegida

- [x] 2.1 PERSONA crea exclusivamente `scripts/verify-checkout-restart.py` con el contenido exacto del bloque siguiente; alternativamente abre una ventana humana solo para esa ruta y revisa su diff. No se edita `scripts/spec-trace.sh` ni se amplía la ventana a `scripts/`. Verificación: `python3 scripts/verify-checkout-restart.py --self-test` en el homelab pasa sin Docker; las aserciones comprueban eliminación de nombres/puertos, rechazo de recursos externos y binds escribibles, y rechazo de etiquetas ajenas.

Contenido propuesto de `scripts/verify-checkout-restart.py` (no crearlo durante propose):

```python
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
        raise SystemExit("Fallo del comando operativo; no se imprime contenido sensible.")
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

    def restore(self):
        if self.paused():
            self.mutate("unpause", "payments-service")
        self.mutate("start", "ordering-service")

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
            self.mutate("start", "ordering-service")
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
```

- [x] 2.2 PERSONA verifica la disponibilidad de `docker compose config --format json` en el homelab, sin ejecutar el drill todavía; confirma los bind mounts de solo lectura y que los JAR de las cuatro aplicaciones estén construidos. Verificación: `--self-test` y revisión de la transformación de `derive`; no mostrar la configuración interpolada ni incluir secretos en el log. Si se necesita cambiar el aislamiento o tocar el stack previo, consultar antes de continuar.

No se requiere ningún cambio en `AGENTS.md`, `application.properties`, `application-test.properties`, `IntegrationTest*`, `TestcontainersConfiguration`, `compose.yaml`, guardianes, reglas, contratos o `spec-trace`. Si aparece esa necesidad durante apply, detenerse y proponer a PERSONA el diff exacto antes de editar; esta propuesta no autoriza cambios adicionales de zona protegida.

## 3. Procedimiento manual documentado, sin ejecutarlo desde el agente

- [x] 3.1 Documentar en `docs/lab-s22.md` los comandos `python3 scripts/verify-checkout-restart.py up`, `arm`, `run <sagaId>`, `restore` y `down`, y la secuencia de design: JAR construidos en homelab, variables solo por entorno, cliente/producto exclusivos, stock inicial conocido, POST autenticado que devuelve 202, Pagos pausado antes del POST y captura publicada antes del kill. Incluir cómo obtener el token sin imprimirlo y cómo preparar las fixtures solo en el proyecto del drill; no usar datos ni credenciales de otro stack. Verificación: revisión del procedimiento contra el contrato HTTP cubierto por `CheckoutOrchestratorRestartIT` y contra `--self-test`; la ejecución queda en 3.2, no se inventa su resultado.
- [x] 3.2 PERSONA ejecuta el drill en el homelab y pega fecha, revisión de Git, versión de Compose, proyecto, sagaId, estados y recuentos saneados en `docs/lab-s22.md`; registra stock inicial y final y neto cobrado igual al importe fijado. Verificación manual: salida con parada real de Pedidos, respuesta publicada durante la parada, COMPLETED/PAID, un CAPTURE, cero REFUND y stock inicial menos unidades compradas. No es un escenario OpenSpec; hasta pegar salida real, esta casilla y la evidencia siguen pendientes. Ante fallo, usar `restore` y conservar el diagnóstico sin tocar contenedores ajenos.

## 4. Regresión integrada y cierre de verificación

- [x] 4.1 Ejecutar todos los IT de ordering e identity en el homelab con el comando siguiente, sin suite concurrente; registrar resultados en la sección de verificación de `docs/lab-s22.md`. Verificación: informes Failsafe sin fallos ni omisiones, incluidos el IT nuevo y la caracterización de API; ningún cambio a la infraestructura común.
- [x] 4.2 Ejecutar después, sin cambiar payments-service, `PaymentCheckoutCaptureIT` y `PaymentCheckoutRestartIT` con el comando siguiente. Verificación: sus escenarios existentes de captura duplicada y persistencia tras reinicio siguen verdes; documentar que Pagos simula la pasarela y que el IT de reinicio termina compensado, no COMPLETED.
- [x] 4.3 Validar el change con `openspec validate verify-checkout-orchestrator-restart --type change --strict`; comprobar el `@DisplayName` exacto del ADDED, aplicar Spotless al trabajo Java y ejecutar `graphify update .` tras modificar código. Verificación: validación sin errores, trazabilidad literal al IT y formato correcto; el harness ejecuta `verify-quality.sh --fast` y se resume su resultado sin sustituirlo por una afirmación manual. PERSONA ejecuta `--full` antes del PR.

Todos los IT de ordering e identity:

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT" -Dspotbugs.skip -Dpmd.skip'
```

Regresión existente de Pagos (se ejecuta después de la anterior):

```bash
bash scripts/remote-run.sh './mvnw -f payments-service/pom.xml -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentCheckoutCaptureIT,PaymentCheckoutRestartIT -Dspotbugs.skip -Dpmd.skip'
```

## Workflow follow-up

- La implementación empieza solo con una nueva petición explícita de apply.
- No archivar ni sincronizar specs desde el agente. PERSONA revisa pruebas, evidencia y diff, cierra cualquier ventana protegida y decide el archivo.
