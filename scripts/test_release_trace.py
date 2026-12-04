"""Regression checks for the delivery gate."""

import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch


spec = importlib.util.spec_from_file_location("release_trace", Path(__file__).with_name("release-trace.py"))
trace = importlib.util.module_from_spec(spec)
spec.loader.exec_module(trace)
BASE = "1" * 40
RECORD = ".github/release-impact/release-trace.json"
DUCKDB_POM = "providers/provider-duckdb/pom.xml"
CATALOG = {("com.approok.provider", "provider-duckdb"): (DUCKDB_POM, "jar")}


class DeliveryGateTest(unittest.TestCase):
    def test_release_tooling_pr_does_not_change_runtime_code(self):
        changes = "\n".join([
            RECORD,
            ".github/workflows/release-trace.yml",
            "CONTRIBUTING.md",
            "scripts/release-pilot/duckdb-consumer/central-settings.xml",
            trace.DUCKDB_CONSUMER,
            "scripts/release-pilot/duckdb-consumer/src/main/java/example/DuckDbSmoke.java",
            "scripts/release-pilot/duckdb-consumer/src/main/resources/duckdb.json",
            trace.PILOT,
            "scripts/release-trace.py",
            "scripts/test_release_trace.py",
        ])
        with (patch.object(trace, "git", side_effect=[changes, changes, BASE]),
              patch.object(trace, "base_runtime_modules", return_value={DUCKDB_POM})):
            paths, new_provider, runtime = trace.changed_records(BASE, CATALOG)
        self.assertEqual(paths, [RECORD])
        self.assertFalse(new_provider)
        self.assertFalse(runtime)
        runtime_file = "providers/provider-duckdb/src/main/java/com/approok/provider/duckdb/DuckDbProvider.java"
        with (patch.object(trace, "git", side_effect=[f"{changes}\n{runtime_file}", changes, BASE]),
              patch.object(trace, "base_runtime_modules", return_value={DUCKDB_POM})):
            self.assertTrue(trace.changed_records(BASE, CATALOG)[2])

    def test_removed_reactor_module_changes_runtime_even_if_its_files_remain(self):
        files = f"{RECORD}\npom.xml\napprook-all/pom.xml"
        with (patch.object(trace, "git", side_effect=[files, RECORD, BASE]),
              patch.object(trace, "base_runtime_modules",
                           return_value={DUCKDB_POM, "approok-cipher-app/pom.xml"})):
            _, provider, runtime = trace.changed_records(BASE, CATALOG)
        self.assertTrue(runtime)
        _, errors = trace.check_record(RECORD, provider, runtime)
        self.assertIn("Runtime changes need product impact", errors)

    def test_candidate_blocks_unassigned_and_future_product_changes(self):
        assigned = {"change": "Assigned fix", "impact": "internal", "target": "9.3.25"}
        unassigned = {"change": "Waiting for a version", "impact": "feature", "target": "unassigned"}
        future = {"change": "Future target", "impact": "feature", "target": "9.3.26"}
        process = {"change": "Tooling change", "impact": "process", "target": "unassigned"}
        selected, errors = trace.candidate_records([assigned, unassigned, future, process], "9.3.25")
        self.assertEqual(selected, [assigned])
        self.assertEqual(errors, [
            "Waiting for a version: included product change targets unassigned, expected 9.3.25",
            "Future target: included product change targets 9.3.26, expected 9.3.25",
        ])

    def test_release_base_scopes_candidate_selection_and_preserves_records(self):
        with patch.object(trace, "git", side_effect=[BASE, RECORD]) as git:
            self.assertEqual(trace.candidate_paths(BASE), [RECORD])
        self.assertEqual(git.call_args.args, ("diff", "--name-only", BASE, "HEAD", "--", trace.IMPACT))
        with patch.object(trace, "git", side_effect=[BASE, ".github/release-impact/removed.json"]):
            with self.assertRaisesRegex(ValueError, "records removed"):
                trace.candidate_paths(BASE)


if __name__ == "__main__":
    unittest.main()
