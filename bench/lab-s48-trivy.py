#!/usr/bin/env python3
"""Lab S48: resumen de Trivy por imagen, para comparar variantes con el mismo criterio que el gate.

Uso: python3 bench/lab-s48-trivy.py ordering:base [ordering:jvm ...]
Gate = HIGH/CRITICAL con arreglo (--severity HIGH,CRITICAL --ignore-unfixed). Los críticos y altos SIN arreglo no
bloquean, pero se cuentan: el gate los ocultaría. Sale con 1 si alguna imagen no pasa o no se pudo escanear.
"""
import collections
import json
import os
import shutil
import subprocess
import sys

TRIVY = shutil.which("trivy") or os.path.expanduser("~/.local/bin/trivy")
GATE = ("CRITICAL", "HIGH")


def scan(image):
    out = subprocess.run(
        [TRIVY, "image", "--quiet", "--timeout", "15m", "--format", "json", "--list-all-pkgs", image],
        check=True, stdout=subprocess.PIPE).stdout
    return json.loads(out)


def main(images):
    failed = False
    for image in images:
        print(f"\n=== {image}")
        try:
            results = scan(image).get("Results") or []
        except subprocess.CalledProcessError as error:
            print(f"ERROR: Trivy terminó con {error.returncode}")
            failed = True
            continue
        rows, unfixed, secrets = {}, collections.Counter(), 0
        for result in results:
            kind = "so" if result.get("Class") == "os-pkgs" else result.get("Type") or result.get("Class")
            packages = len(result.get("Packages") or [])
            severities = collections.Counter()
            for vuln in result.get("Vulnerabilities") or []:
                severities[vuln["Severity"]] += 1
                if vuln["Severity"] not in GATE:
                    continue
                if vuln.get("Status") == "fixed":
                    key = (GATE.index(vuln["Severity"]), kind, vuln["PkgName"], vuln["InstalledVersion"])
                    rows.setdefault(key, []).append((vuln["VulnerabilityID"], vuln.get("FixedVersion", "")))
                else:
                    unfixed[vuln["Severity"]] += 1
            found = len(result.get("Secrets") or [])
            secrets += found
            if packages or severities or found:
                print(f"  {kind}: {packages} paquetes, hallazgos {dict(severities) or 0}, secretos {found}")
        for (level, kind, name, version), vulns in sorted(rows.items()):
            fixes = " | ".join(sorted({fix for _, fix in vulns}))
            ids = ", ".join(sorted({cve for cve, _ in vulns}))
            print(f"  {GATE[level]:8} [{kind}] {name} {version} -> {fixes}  ({ids})")
        blocked = bool(rows) or bool(secrets)
        failed |= blocked
        print(f"  Altos/críticos sin arreglo (el gate no los muestra): {dict(unfixed) or 0}")
        print(f"  GATE: {'ROJO' if blocked else 'VERDE'}")
    return 1 if failed else 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    sys.exit(main(sys.argv[1:]))
