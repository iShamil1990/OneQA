import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from uuid import uuid4

import allure_results as allure
import worker


class AllureResultsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.result = {"uuid": str(uuid4()), "name": "Проверка", "status": "passed"}
        self.demo = [sys.executable, str(Path(__file__).parent / "examples" / "allure_demo.py")]

    def write(self, name, data):
        (self.root / name).write_text(json.dumps(data), encoding="utf-8")

    def test_reads_real_launcher_directory_with_bom_context_and_nested_steps(self):
        with patch.dict(os.environ, {"ONEQA_AGENT_TOKEN": "private", "VANESSA_ALLUREPATHBASE": "old",
                                     "VANESSA_КаталогВыгрузкиAllure": "old"}):
            delivery = worker.execute(self.root, self.demo, 10, "allure")
        self.assertEqual("FAILED", delivery["status"])
        self.assertNotIn("uploads", delivery)
        passed, failed = delivery["scenarios"]
        self.assertEqual("PASSED", passed["status"])
        self.assertEqual("Заказ клиента", failed["featureName"])
        self.assertEqual("Сумма не совпала", failed["errorMessage"])
        self.assertEqual(["[Before] Подключение клиента", "Проверка суммы", "  Тогда сумма равна 100"],
                         [s["text"] for s in failed["steps"]])
        self.assertEqual([0, 1, 2], [s["index"] for s in failed["steps"]])
        self.assertEqual(275, failed["steps"][2]["durationMs"])
        self.assertEqual("FAILED", failed["steps"][2]["status"])
        self.assertEqual("Получено 90", failed["steps"][2]["errorMessage"])
        self.assertEqual(["SCREENSHOT", "LOG"], [a["kind"] for a in failed["artifacts"]])

    def test_fresh_results_override_inherited_paths(self):
        env = {"VANESSA_ALLUREPATHBASE": "/old", "VANESSA_КаталогВыгрузкиAllure": "/old",
               "VANESSA_allurepath": "/old", "VANESSA_featurepath": "/features"}
        allure.configure(env, self.root / "allure-results")
        self.assertNotIn("/old", env.values())
        self.assertEqual("/features", env["VANESSA_featurepath"])
        self.assertEqual(str(self.root / "allure-results"), env["VANESSA_allurepath"])

    def test_preserves_attempts_skips_unrelated_json_and_scopes_context(self):
        self.write("categories.json", [{"name": "ignore"}])
        self.write("one-result.json", self.result | {"start": 1, "status": "skipped"})
        self.write("two-result.json", self.result | {"uuid": "another", "start": 2, "status": "pending",
                   "labels": [{"name": "suite", "value": "Проверки"}]})
        self.write("abc-container.json", {"children": ["another"], "afters": [
            {"name": "Завершение", "status": "unknown", "start": 4, "stop": 3}]})
        first, second = allure.read_results(self.root)
        self.assertEqual([], first["steps"])
        self.assertEqual("SKIPPED", first["status"])
        self.assertEqual("Проверки", second["featureName"])
        self.assertEqual("FAILED", second["status"])
        self.assertEqual("FAILED", second["steps"][0]["status"])
        self.assertIsNone(second["steps"][0]["durationMs"])

    def test_fits_backend_limits_and_omits_absolute_or_relative_path_sources(self):
        self.write("test-result.json", self.result | {
            "name": "я" * 298 + "😀" * 10, "statusDetails": {"message": "ю" * 5000},
            "attachments": [{"source": s} for s in ("../x", "a/b", "C:\\x", "/tmp/file", "file:stream")]
                           + [{"source": f"{i}.log"} for i in range(60)]
        })
        result, = allure.read_results(self.root)
        self.assertLessEqual(len(result["scenarioName"].encode("utf-16-le")), 600)
        self.assertEqual(4000, len(result["errorMessage"]))
        self.assertEqual(50, len(result["artifacts"]))
        self.assertEqual("0.log", result["artifacts"][0]["reference"])

    def test_bad_input_never_returns_a_partial_pass(self):
        self.write("one-result.json", self.result)
        for bad in (self.result, self.result | {"uuid": "2", "steps": [{"name": "a", "status": "passed"}] * 1001},
                    self.result | {"uuid": "2", "name": "x\0y"}, self.result | {"uuid": "2", "status": "?"}):
            self.write("bad-result.json", bad)
            with self.assertRaises((ValueError, KeyError)):
                allure.read_results(self.root)

    def test_worker_outcome_for_torn_empty_nonzero_passed_and_all_skipped_reports(self):
        for entry, code, expected in (("", 0, "FAILED"), ("{", 0, "FAILED"),
                                      (json.dumps(self.result), 1, "FAILED"),
                                      (json.dumps(self.result), 0, "PASSED"),
                                      (json.dumps(self.result | {"status": "skipped"}), 0, "FAILED")):
            with self.subTest(entry=entry, code=code), tempfile.TemporaryDirectory() as state:
                command = [sys.executable, "-c", """
import os, sys
from pathlib import Path
if sys.argv[1]:
    (Path(os.environ["ONEQA_ALLURE_DIR"]) / "run-result.json").write_text(sys.argv[1])
sys.exit(int(sys.argv[2]))
""", entry, str(code)]
                result = worker.execute(Path(state), command, 10, "allure")
                self.assertEqual(expected, result["status"])
                self.assertEqual(int(entry.startswith('{"')), len(result["scenarios"]))

    def test_uploads_are_opt_in_and_replay_never_sends_replaced_files(self):
        delivery = worker.execute(self.root, self.demo, 10, "allure", True)
        files, = delivery["uploads"].values()
        self.assertEqual(2, len(files))
        directory = self.root / "allure-results"
        log = next(f for f in files if f.endswith(".txt"))
        (directory / log).write_text("changed", encoding="utf-8")
        saved = {"id": str(uuid4()), "artifacts": [
            {"reference": name, "id": str(uuid4()), "sizeBytes": None} for name in files]}
        with patch.object(worker, "post") as post:
            worker.send_attachments(None, "url", "token", saved, directory, files)
            post.assert_called_once()
            self.assertTrue(post.call_args.args[-1].startswith(b"\x89PNG"))
            for entry in saved["artifacts"]:
                entry["sizeBytes"] = 20
            worker.send_attachments(None, "url", "token", saved, directory, files)
            self.assertEqual(1, post.call_count)

    def test_upload_policy_rejection_keeps_reference_but_temporary_errors_propagate(self):
        delivery = worker.execute(self.root, self.demo, 10, "allure", True)
        files, = delivery["uploads"].values()
        directory = self.root / "allure-results"
        saved = {"id": str(uuid4()), "artifacts": [
            {"reference": name, "id": str(uuid4()), "sizeBytes": None} for name in files]}
        for code in (413, 415, 403, 503):
            error = HTTPError("url", code, "", {}, None)
            with self.subTest(code=code), patch.object(worker, "post", side_effect=[error, None]) as post:
                if code in (413, 415):
                    worker.send_attachments(None, "url", "token", saved, directory, files)
                    self.assertEqual(2, post.call_count)
                else:
                    with self.assertRaises(HTTPError):
                        worker.send_attachments(None, "url", "token", saved, directory, files)

    def test_upload_disallows_links_arbitrary_names_large_files_and_wrong_types(self):
        name = f"{uuid4()}-attachment.png"
        source = self.root / name
        source.write_bytes(b"not an image")
        with self.assertRaises(ValueError):
            allure.attachment_bytes(self.root, name)
        source.write_bytes(b"\x89PNG\r\n\x1a\n" + bytes(allure.MAX_FILE))
        for bad in (name, "../" + name, "passwords.txt", f"{uuid4()}-attachment.csv"):
            with self.assertRaises(ValueError):
                allure.attachment_bytes(self.root, bad)
        link = f"{uuid4()}-attachment.txt"
        try:
            (self.root / link).symlink_to(source)
        except OSError:
            self.skipTest("Symlinks not available on this host")
        with self.assertRaises(ValueError):
            allure.attachment_bytes(self.root, link)

    def test_limits_upload_budget_across_scenarios(self):
        name = f"{uuid4()}-attachment.txt"
        (self.root / name).write_bytes(b"log")
        cases = [{"externalId": str(i), "artifacts": [{"reference": name}]} for i in range(3)]
        with patch.object(allure, "MAX_RUN", 6):
            self.assertEqual(["0", "1"], list(allure.plan_uploads(self.root, cases)))


if __name__ == "__main__":
    unittest.main()
