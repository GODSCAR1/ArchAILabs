#!/usr/bin/env python3
"""Lab S24 paso 11: exige que muera el mutante que elimina la condición de appliedEvents.

El mutante quita la llamada a excludeAppliedEvent (el filtro appliedEvents $ne eventId) en
ProductSalesViewMongoAdapter. Tiene que matarlo el test de duplicado por Kafka, no solo un test
unitario con mocks, y ningún otro mutante del adaptador puede sobrevivir ni quedar sin cobertura.
"""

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


ADAPTER = "ProductSalesViewMongoAdapter"
GUARD = "excludeAppliedEvent"
CASE = "should_apply_once_when_same_event_is_delivered_twice"
UNDETECTED = ("SURVIVED", "NO_COVERAGE")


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
    mine = [m for m in mutations if m.findtext("mutatedClass", "").endswith("." + ADAPTER)]
    if not mine:
        raise ValueError(f"El informe no tiene mutantes de {ADAPTER}")
    undetected = [m for m in mine if m.get("status") in UNDETECTED]
    if undetected:
        lines = ", ".join(
            f"{m.findtext('mutatedMethod')}:{m.findtext('lineNumber')} {m.get('status')}" for m in undetected)
        raise ValueError(f"{ADAPTER}: mutantes sin detectar ({lines})")
    guards = [m for m in mine if GUARD in m.findtext("description", "")]
    if not guards:
        raise ValueError(f"No se generó el mutante que elimina {GUARD}")
    for mutation in guards:
        killers = mutation.findtext("killingTests") or mutation.findtext("killingTest", "")
        if mutation.get("status") != "KILLED" or CASE not in killers:
            raise ValueError(f"{GUARD}: {mutation.get('status')}, tests={killers or 'ninguno'}")
    return [f"{ADAPTER}: {len(mine)} mutantes detectados; {GUARD} KILLED, entre otros, por {CASE}"]


class GateSelfTest(unittest.TestCase):
    def test_missing_report(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaises(ValueError):
                check(Path(directory) / "missing.xml")

    def test_missing_mutant(self):
        self.assert_result(self.report(guard_status=None), False)

    def test_guard_survives(self):
        self.assert_result(self.report(guard_status="SURVIVED"), False)

    def test_guard_killed_only_by_unit_test(self):
        self.assert_result(self.report(guard_status="KILLED", killers="example.UnitTest.other"), False)

    def test_other_mutant_without_coverage(self):
        self.assert_result(self.report(guard_status="KILLED", other_status="NO_COVERAGE"), False)

    def test_killed(self):
        self.assert_result(self.report(guard_status="KILLED"), True)

    def test_timed_out_counts_as_detected(self):
        self.assert_result(self.report(guard_status="KILLED", other_status="TIMED_OUT"), True)

    def test_rejects_entities(self):
        bomb = '<?xml version="1.0"?><!DOCTYPE m [<!ENTITY a "x">]><mutations>&a;</mutations>'
        self.assert_result(bomb, False)

    def assert_result(self, xml, succeeds):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / "mutations.xml"
            report.write_text(xml, encoding="utf-8")
            if succeeds:
                self.assertEqual(len(check(report)), 1)
            else:
                with self.assertRaises(ValueError):
                    check(report)

    @staticmethod
    def report(guard_status, other_status="KILLED", killers=None):
        root = ET.Element("mutations")
        rows = [("revertSale", "removed negation", other_status, "example.UnitTest.other")]
        if guard_status:
            rows.append(("apply", f"removed call to example/{ADAPTER}::{GUARD}", guard_status,
                         killers or f"example.UnitTest.other|example.IT.{CASE}"))
        for method, description, status, killing in rows:
            mutation = ET.SubElement(root, "mutation", status=status)
            for key, value in {
                "mutatedClass": "example." + ADAPTER,
                "mutatedMethod": method,
                "lineNumber": "1",
                "description": description,
                "killingTests": killing,
            }.items():
                ET.SubElement(mutation, key).text = value
        return ET.tostring(root, encoding="unicode")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", nargs="?", type=Path,
                        default=Path("catalog-service/target/pit-reports/sales-view/mutations.xml"))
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
