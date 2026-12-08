#!/usr/bin/env python3
"""Comprueba que cada escenario vigente de las specs tiene un @DisplayName literal.

Un escenario de openspec/specs deja de exigirse cuando este change lo elimina o lo modifica
(REMOVED/MODIFIED): en ese caso manda el escenario del delta. Uso:
    python openspec/changes/activate-checkout-invoice-step/check-scenarios.py
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
CHANGE = ROOT / "openspec" / "changes" / "activate-checkout-invoice-step"
SPECS = ROOT / "openspec" / "specs"
TEST_ROOTS = [
    ROOT / "src" / "test",
    ROOT / "catalog-service" / "src" / "test",
    ROOT / "payments-service" / "src" / "test",
    ROOT / "gateway" / "src" / "test",
]

REQUIREMENT = re.compile(r"^### Requirement: (.+)$")
SCENARIO = re.compile(r"^#### Scenario: (.+)$")
DISPLAY_NAME = re.compile(r'@DisplayName\("((?:[^"\\]|\\.)*)"\)')


def parse(path: Path) -> list[tuple[str, str]]:
    """Devuelve (requisito, escenario) en orden."""
    found: list[tuple[str, str]] = []
    requirement = ""
    for line in path.read_text(encoding="utf-8").splitlines():
        heading = REQUIREMENT.match(line)
        if heading:
            requirement = heading.group(1).strip()
            continue
        scenario = SCENARIO.match(line)
        if scenario and requirement:
            found.append((requirement, scenario.group(1).strip()))
    return found


def delta_scope(change: Path) -> dict[str, tuple[set[str], set[str]]]:
    """Por capacidad: requisitos REMOVED y MODIFIED que sustituye el delta."""
    scope: dict[str, tuple[set[str], set[str]]] = {}
    for path in sorted((change / "specs").rglob("*.md")):
        capability = path.parent.name
        section = ""
        removed: set[str] = set()
        modified: set[str] = set()
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.startswith("## "):
                section = line[3:].strip()
                continue
            heading = REQUIREMENT.match(line)
            if not heading:
                continue
            if section == "REMOVED Requirements":
                removed.add(heading.group(1).strip())
            elif section == "MODIFIED Requirements":
                modified.add(heading.group(1).strip())
        scope[capability] = (removed, modified)
    return scope


def delta_scenarios(change: Path) -> set[str]:
    scenarios: set[str] = set()
    for path in sorted((change / "specs").rglob("*.md")):
        for _, scenario in parse(path):
            scenarios.add(scenario)
    return scenarios


def main_spec_scenarios(scope: dict[str, tuple[set[str], set[str]]]) -> set[str]:
    scenarios: set[str] = set()
    for path in sorted(SPECS.rglob("*.md")):
        capability = path.parent.name
        removed, modified = scope.get(capability, (set(), set()))
        for requirement, scenario in parse(path):
            if requirement in removed or requirement in modified:
                continue
            scenarios.add(scenario)
    return scenarios


def display_names() -> set[str]:
    names: set[str] = set()
    for root in TEST_ROOTS:
        if not root.exists():
            continue
        for path in root.rglob("*.java"):
            text = path.read_text(encoding="utf-8", errors="ignore")
            for match in DISPLAY_NAME.finditer(text):
                names.add(match.group(1).replace('\\"', '"'))
    return names


def main() -> int:
    expected = main_spec_scenarios(delta_scope(CHANGE)) | delta_scenarios(CHANGE)
    available = display_names()
    missing = sorted(expected - available)
    if missing:
        print(f"Faltan {len(missing)} escenarios sin @DisplayName literal:")
        for scenario in missing:
            print(f"  - {scenario}")
        return 1
    print(f"OK: {len(expected)} escenarios vigentes tienen @DisplayName literal.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
