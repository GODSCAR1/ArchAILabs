#!/usr/bin/env python3
"""Lab S25 pasos 1 y 9: tabla por fases a partir de una ejecución de bench/run-resilience.sh.

Uso: python3 bench/resilience-table.py bench/results/<fecha>
Lee phases.txt, raw.csv (salida CSV de k6), db-connections.csv, payments-lag.csv, sagas.csv y
gateway-latency.txt.
"""
import csv
import json
import math
import re
import sys
from datetime import datetime
from pathlib import Path

RUN = Path(sys.argv[1])
PHASES = ("antes", "durante", "después")


def read_phases():
    marks = {}
    for line in (RUN / "phases.txt").read_text().split():
        key, value = line.split("=")
        marks[key] = int(value)
    return marks["start"], marks["fault"], marks["recovery"]


START, FAULT, RECOVERY = read_phases()


def phase(ts):
    if ts < FAULT:
        return "antes"
    if ts < RECOVERY:
        return "durante"
    return "después"


def percentile(values, p):
    if not values:
        return None
    ordered = sorted(values)
    index = max(0, math.ceil(p / 100 * len(ordered)) - 1)
    return ordered[index]


def fmt_ms(value):
    return "—" if value is None else f"{value:.0f} ms"


def fmt_s(value):
    return "—" if value is None else f"{value:.1f} s"


durations = {(name, ph): [] for name in ("catalog", "order") for ph in PHASES}
statuses = {ph: [0, 0] for ph in PHASES}  # GET /api/orders/{id}: [errores, total]
failures = {ph: [] for ph in PHASES}
outcomes = {ph: {} for ph in PHASES}
first_paid_after_recovery = None

with open(RUN / "raw.csv", newline="") as handle:
    for row in csv.DictReader(handle):
        metric = row["metric_name"]
        ts = int(float(row["timestamp"]))
        ph = phase(ts)
        name = row.get("name", "")
        if metric == "http_req_duration" and name in ("catalog", "order"):
            durations[(name, ph)].append(float(row["metric_value"]))
            if name == "order":
                statuses[ph][1] += 1
                if row.get("status") != "200":
                    statuses[ph][0] += 1
        elif metric == "checkout_failure_seconds":
            failures[ph].append(float(row["metric_value"]))
        elif metric == "checkout_outcome":
            tags = dict(
                part.split("=", 1) for part in row.get("extra_tags", "").split("&") if "=" in part
            )
            outcome = tags.get("outcome", "?")
            outcomes[ph][outcome] = outcomes[ph].get(outcome, 0) + 1
            if outcome == "PAID" and ts >= RECOVERY:
                if first_paid_after_recovery is None or ts < first_paid_after_recovery:
                    first_paid_after_recovery = ts


def by_phase(file, column):
    values = {ph: [] for ph in PHASES}
    path = RUN / file
    if path.exists():
        with open(path, newline="") as handle:
            for row in csv.DictReader(handle):
                if row.get(column):
                    values[phase(int(row["timestamp"]))].append(float(row[column]))
    return {ph: (max(v) if v else None) for ph, v in values.items()}


def fmt_count(value):
    return "—" if value is None else f"{value:.0f}"


def error_rate(ph):
    errors, total = statuses[ph]
    return "—" if total == 0 else f"{100 * errors / total:.1f} % ({errors}/{total})"


# SAGA de la prueba, por la fase en que se creó el pedido: estado final y tiempo hasta el final.
saga_outcomes = {ph: {} for ph in PHASES}
saga_failure_seconds = {ph: [] for ph in PHASES}
saga_path = RUN / "sagas.csv"
if saga_path.exists():
    for line in saga_path.read_text().splitlines():
        if not line.strip():
            continue
        created, updated, state, reason = line.split(",")
        ph = phase(int(created))
        key = f"{state}/{reason}" if reason else state
        saga_outcomes[ph][key] = saga_outcomes[ph].get(key, 0) + 1
        if reason:
            saga_failure_seconds[ph].append(int(updated) - int(created))

payments_busy = by_phase("db-connections.csv", "payments_busy")
payments_in_tx = by_phase("db-connections.csv", "payments_idle_in_tx")
ordering_busy = by_phase("db-connections.csv", "ordering_busy")
payments_lag = by_phase("payments-lag.csv", "payments_lag")

print("| Medida | Antes del fallo | Durante el fallo | Tras retirar la latencia |")
print("|---|---|---|---|")
row = lambda label, cells: print(f"| {label} | " + " | ".join(cells) + " |")  # noqa: E731
row("Latencia p95 de GET /api/products", [fmt_ms(percentile(durations[("catalog", ph)], 95)) for ph in PHASES])
row("Latencia p95 de GET /api/orders/{id}", [fmt_ms(percentile(durations[("order", ph)], 95)) for ph in PHASES])
row("Tasa de errores de GET /api/orders/{id}", [error_rate(ph) for ph in PHASES])
row(
    "Tiempo hasta el fallo del checkout (SAGA: mediana / máx.)",
    [
        "—"
        if not saga_failure_seconds[ph]
        else f"{fmt_s(percentile(saga_failure_seconds[ph], 50))} / {fmt_s(max(saga_failure_seconds[ph]))}"
        for ph in PHASES
    ],
)
row(
    "SAGA por resultado final (fase de creación)",
    [", ".join(f"{k} {v}" for k, v in sorted(saga_outcomes[ph].items())) or "—" for ph in PHASES],
)
row(
    "Checkouts vistos por k6 en 45 s de sondeo",
    [", ".join(f"{k} {v}" for k, v in sorted(outcomes[ph].items())) or "—" for ph in PHASES],
)
row("Conexiones ocupadas (máx.) de payments-service", [fmt_count(payments_busy[ph]) for ph in PHASES])
row("…de ellas idle in transaction (máx.)", [fmt_count(payments_in_tx[ph]) for ph in PHASES])
row("Conexiones ocupadas (máx.) de ordering-service", [fmt_count(ordering_busy[ph]) for ph in PHASES])
row("Lag del consumidor de pagos (máx.)", [fmt_count(payments_lag[ph]) for ph in PHASES])

print()
recovery = (
    "no se observó ningún PAID tras retirar la latencia"
    if first_paid_after_recovery is None
    else f"{first_paid_after_recovery - RECOVERY} s hasta el primer checkout PAID terminado"
)
print(f"Recuperación tras retirar la latencia: {recovery}.")

latencies = [
    float(line) * 1000
    for line in (RUN / "gateway-latency.txt").read_text().split()
    if line.strip()
]
print(
    f"Pasarela simulada sin fallo ({len(latencies)} capturas directas por Toxiproxy): "
    f"p50 {fmt_ms(percentile(latencies, 50))}, p99 {fmt_ms(percentile(latencies, 99))}, "
    f"máx. {fmt_ms(max(latencies) if latencies else None)}."
)


# Paso 9: llamadas recibidas por la pasarela por fase y transiciones del circuito.
journal_path = RUN / "gateway-journal.json"
if journal_path.exists():
    calls = {ph: {"captura": 0, "devolución": 0} for ph in PHASES}
    for entry in json.loads(journal_path.read_text() or "{}").get("requests", []):
        request = entry.get("request", {})
        ts = int(request.get("loggedDate", 0) / 1000)
        if ts < START or request.get("method") != "POST":
            continue
        kind = "devolución" if "/refunds" in request.get("url", "") else "captura"
        calls[phase(ts)][kind] += 1
    print()
    print("| Llamadas recibidas por la pasarela | " + " | ".join(PHASES) + " |")
    print("|---|---|---|---|")
    for kind in ("captura", "devolución"):
        print(f"| {kind} | " + " | ".join(str(calls[ph][kind]) for ph in PHASES) + " |")

circuit_path = RUN / "circuit.txt"
if circuit_path.exists():
    transitions = []
    for line in circuit_path.read_text().splitlines():
        stamp = re.search(r"(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})", line)
        change = re.search(r"state (\w+) -> (\w+)", line)
        if stamp and change:
            ts = int(datetime.fromisoformat(stamp.group(1) + "+00:00").timestamp())
            transitions.append((ts, change.group(1), change.group(2)))
    print()
    if not transitions:
        print("Circuito paymentGateway: sin transiciones registradas.")
    else:
        opened = [ts for ts, _, to in transitions if to == "OPEN" and ts >= FAULT]
        if opened:
            print(f"Tiempo desde el inicio del fallo hasta que se abre el circuito: {opened[0] - FAULT} s.")
        print("Estado del circuito paymentGateway (segundos desde el inicio de la prueba):")
        for ts, before, after in transitions:
            print(f"- {ts - START:>4} s ({phase(ts)}): {before} -> {after}")
