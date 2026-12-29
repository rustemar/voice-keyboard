"""Check the ARM64 operator audit without downloading speech models or installing ORT."""
import importlib.util
from pathlib import Path
import sys
import unittest
from unittest.mock import patch


GIGAAM = Path(__file__).resolve().parents[1] / "local-asr/gigaam"


def load(name):
    spec = importlib.util.spec_from_file_location(name, GIGAAM / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class Arm64ProfileTests(unittest.TestCase):
    def test_preview_and_release_pin_the_same_operators(self):
        with patch.object(sys, "path", sys.path.copy()):
            preview = load("build_runtime")
        lock = preview.ort.read_lock()
        self.assertEqual(preview.OPS, preview.ort.ARM64_OPS)
        self.assertEqual(preview.OPS_SHA, lock["arm64_operators_sha256"])

    def test_partial_audit_checks_nano_operators_but_all_models_require_exact_match(self):
        audit = load("check_operators")
        # These two kernels were absent from the previous decoder and encoder profile.
        operators = {("ai.onnx", 16, "LessOrEqual"), ("ai.onnx", 16, "GreaterOrEqual")}
        with patch.object(audit, "verified_graphs", return_value=[]) as verify, \
                patch.object(audit, "graph_operators", return_value=operators), patch("builtins.print"):
            audit.check("giga", nano="nano")
            self.assertIn(("nano", audit.NANO), verify.call_args.args[0])
            self.assertEqual(set(audit.NANO), {"decoder-model.int8.onnx", "encoder-model.int8.onnx"})
            audit.check("giga", multi="multi", parakeet="parakeet")
            with self.assertRaisesRegex(RuntimeError, "Unused in profile"):
                audit.check("giga", multi="multi", parakeet="parakeet", nano="nano")
            operators.add(("ai.onnx", 999, "GreaterOrEqual"))
            with self.assertRaisesRegex(RuntimeError, "Missing from profile"):
                audit.check("giga", nano="nano")
