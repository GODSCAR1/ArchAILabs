#!/usr/bin/env python3
"""scripts/it-shards.py — reparte los IT de la raíz (ordering-service) en N trozos (lab S47).

Uso:
  it-shards.py K N                  clases de IT del trozo K (nombres simples, separadas por comas)
  it-shards.py K N --payments-jar   "yes" si el trozo K necesita el JAR de payments-service, si no "no"
  it-shards.py N --plan             el reparto completo, con la carga estimada de cada trozo

Reparto determinista (LPT): de la clase más lenta a la más rápida, cada una al trozo con menos carga.
Los tiempos salen de scripts/it-timings.txt (medidos en CI); una clase sin medir cuenta 15 s.
- El trozo 1 lleva además las comprobaciones estáticas, las capas 1 y 2 y los unitarios (carga inicial),
  y OpenApiExportIT, que genera el contrato que valida la sección de contratos de ese mismo trozo.
- Las clases que arrancan el JAR de payments-service van juntas: se empaqueta en un solo trozo.
Lo invoca verify-quality.sh (--part tests:K/N). Zona protegida: solo lo edita una persona.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
TEST_DIR = ROOT / "src" / "test" / "java"
TIMINGS = ROOT / "scripts" / "it-timings.txt"
DEFAULT_SECONDS = 15.0
SHARD1_BASE = 220.0  # specs, capas 1 y 2, contratos, observabilidad y unitarios (medido en CI)
PINNED_SHARD1 = {"OpenApiExportIT"}
JAR_MARKER = "CheckoutPaymentsParticipant"


def sources():
    files = {}
    for path in sorted(TEST_DIR.rglob("*.java")):
        files.setdefault(path.stem, path)
    return files


def it_classes(files):
    names = []
    for name, path in files.items():
        if name.endswith("IT") and not re.search(r"\babstract\s+class\b", path.read_text(encoding="utf-8")):
            names.append(name)
    return names


def needs_jar(name, files, depth=0):
    path = files.get(name)
    if path is None or depth > 4:
        return False
    text = path.read_text(encoding="utf-8")
    if JAR_MARKER in text:
        return True
    parent = re.search(r"\bclass\s+" + re.escape(name) + r"\b[^{]*?\bextends\s+(\w+)", text)
    return bool(parent) and needs_jar(parent.group(1), files, depth + 1)


def timings():
    result = {}
    for line in TIMINGS.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#"):
            seconds, name = line.split(maxsplit=1)
            result[name] = float(seconds)
    return result


def plan(shards):
    files = sources()
    names = it_classes(files)
    times = timings()
    weight = {n: times.get(n, DEFAULT_SECONDS) for n in names}
    jar = sorted(n for n in names if needs_jar(n, files))
    units = []  # (peso, etiqueta, clases)
    if jar:
        units.append((sum(weight[n] for n in jar), "payments-jar", jar))
    units += [(weight[n], n, [n]) for n in names if n not in jar and n not in PINNED_SHARD1]
    loads = [0.0] * shards
    members = [[] for _ in range(shards)]
    loads[0] = SHARD1_BASE
    for n in sorted(PINNED_SHARD1 & set(names)):
        loads[0] += weight[n]
        members[0].append(n)
    for w, _, classes in sorted(units, key=lambda u: (-u[0], u[1])):
        i = min(range(shards), key=lambda k: (loads[k], k))
        loads[i] += w
        members[i] += classes
    return loads, [sorted(m) for m in members], set(jar)


def main(argv):
    if len(argv) == 2 and argv[1] == "--plan":
        n = int(argv[0])
        loads, members, jar = plan(n)
        for k in range(n):
            flag = " (+ JAR de payments)" if jar & set(members[k]) else ""
            print(f"trozo {k + 1}/{n}: {loads[k] / 60:.1f} min estimados, {len(members[k])} clases{flag}")
        return 0
    if len(argv) not in (2, 3) or (len(argv) == 3 and argv[2] != "--payments-jar"):
        print(__doc__.strip().splitlines()[2:6], file=sys.stderr)
        return 64
    k, n = int(argv[0]), int(argv[1])
    if not 1 <= k <= n:
        print(f"trozo {k} fuera de 1..{n}", file=sys.stderr)
        return 64
    _, members, jar = plan(n)
    if len(argv) == 3:
        print("yes" if jar & set(members[k - 1]) else "no")
    else:
        print(",".join(members[k - 1]))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
