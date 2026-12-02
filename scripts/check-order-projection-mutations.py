#!/usr/bin/env python3
"""Exige el mutante real que elimina Query.addCriteria(version < N), en ambos proyectores."""

import argparse
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET  # solo para construir informes en el self-test, nunca para parsear

try:
    # Parser endurecido: rechaza DTD, entidades y referencias externas (XXE y "bombas XML").
    from defusedxml import ElementTree as SafeET
    from defusedxml.common import DefusedXmlException
except ImportError:  # pragma: no cover - entorno sin la dependencia
    SafeET = None
    DefusedXmlException = ValueError


PROJECTORS = ("OrderSummaryProjector", "OrderDetailProjector")
CASE = "should_keep_paid_version_when_payment_start_arrives_late"


def check(report):
    if not report.is_file():
        raise ValueError(f"Falta el informe PIT: {report}")
    if SafeET is None:
        raise ValueError("falta defusedxml: python -m pip install -r scripts/requirements.txt")
    try:
        mutations = SafeET.parse(report).getroot().findall(".//mutation")
    except DefusedXmlException as error:
        raise ValueError("Informe PIT con DTD o entidades: rechazado") from error
    except ET.ParseError as error:
        raise ValueError("Informe PIT XML inválido") from error
    evidence = []
    for projector in PROJECTORS:
        matches = [
            mutation for mutation in mutations
            if mutation.findtext("mutatedClass", "").endswith("." + projector)
            and mutation.findtext("mutatedMethod") == "project"
            and "Query::addCriteria" in mutation.findtext("description", "")
            and "NonVoidMethodCallMutator" in mutation.findtext("mutator", "")
        ]
        if not matches:
            raise ValueError(f"No se generó el mutante de versión de {projector}")
        for mutation in matches:
            status = mutation.get("status")
            # Con fullMutationMatrix, killingTests lista todos los tests que lo matan (separados por |).
            killers = mutation.findtext("killingTests") or mutation.findtext("killingTest", "")
            if status != "KILLED" or CASE not in killers:
                raise ValueError(f"{projector}: versión {status}, tests={killers or 'ninguno'}")
            evidence.append(f"{projector}: KILLED, entre otros, por {CASE}")
    return evidence


class GateSelfTest(unittest.TestCase):
    def test_missing_report(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):
                check(Path(directory) / "missing.xml")

    def test_missing_mutant(self):
        self.assert_result("<mutations/>", False)

    def test_survivor(self):
        self.assert_result(self.report("SURVIVED"), False)

    def test_killed(self):
        self.assert_result(self.report("KILLED"), True)

    def test_rejects_entities(self):
        bomb = '<?xml version="1.0"?><!DOCTYPE m [<!ENTITY a "x">]><mutations>&a;</mutations>'
        self.assert_result(bomb, False)

    def test_killed_by_another_test_only(self):
        self.assert_result(self.report("KILLED").replace("|example.IT." + CASE, ""), False)

    def assert_result(self, xml, succeeds):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            report.write_text(xml, encoding="utf-8")
            if succeeds:
                self.assertEqual(len(check(report)), 2)
            else:
                with self.assertRaises(ValueError):
                    check(report)

    @staticmethod
    def report(status):
        root = ET.Element("mutations")
        for projector in PROJECTORS:
            mutation = ET.SubElement(root, "mutation", status=status)
            for key, value in {
                "mutatedClass": "example." + projector,
                "mutatedMethod": "project",
                "description": "removed call to Query::addCriteria",
                "mutator": "NonVoidMethodCallMutator",
                "killingTests": "example.IT.other|example.IT." + CASE,
            }.items():
                ET.SubElement(mutation, key).text = value
        return ET.tostring(root, encoding="unicode")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", nargs="?", type=Path,
                        default=Path("target/pit-reports/order-projections/mutations.xml"))
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        suite = unittest.defaultTestLoader.loadTestsFromTestCase(GateSelfTest)
        return 0 if unittest.TextTestRunner().run(suite).wasSuccessful() else 1
    try:
        print("\n".join(check(args.report)))
    except ValueError as error:
        parser.exit(1, f"AC/DC: {error}\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
