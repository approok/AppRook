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
RELEASE_RECORD = ".github/release-impact/release-0.2.0.json"
POM_010 = "<project><version>0.1.0</version></project>"
POM_020 = "<project><version>0.2.0</version></project>"


class DeliveryGateTest(unittest.TestCase):
    def test_standalone_snowflake_stays_in_the_catalog_and_out_of_the_aggregate(self):
        coordinate = ("com.approok.provider", "provider-snowflake")
        version, catalog, errors = trace.check_versions([], None)
        self.assertIn(coordinate, catalog)
        self.assertEqual(errors, [])

        models = trace.project_models()
        dependencies = models["approok-all/pom.xml"].find("{*}dependencies")
        bundled = next(dep for dep in dependencies if trace.field(dep, "artifactId") == "provider-duckdb")
        dependencies.remove(bundled)
        dependencies.append(trace.ET.fromstring(f"""
            <dependency>
                <groupId>{coordinate[0]}</groupId>
                <artifactId>{coordinate[1]}</artifactId>
                <version>{version}</version>
            </dependency>
        """))
        with patch.object(trace, "project_models", return_value=models):
            _, _, errors = trace.check_versions([], None)
        self.assertIn("approok-all/pom.xml: missing runtime dependency com.approok.provider:provider-duckdb", errors)
        self.assertIn("approok-all/pom.xml: standalone adapter must be declared separately: "
                      "com.approok.provider:provider-snowflake", errors)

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
        with (patch.object(trace, "git", side_effect=[files, RECORD, BASE, POM_010]),
              patch.object(trace, "parse_pom", return_value=trace.ET.fromstring(POM_010)),
              patch.object(trace, "base_runtime_modules",
                           return_value={DUCKDB_POM, "approok-cipher-app/pom.xml"})):
            _, provider, runtime = trace.changed_records(BASE, CATALOG)
        self.assertTrue(runtime)
        _, errors = trace.check_record(RECORD, provider, runtime)
        self.assertIn("Runtime changes need product impact", errors)

    def test_release_assignment_allows_only_existing_targets_and_prepared_notes(self):
        original = {"target": "unassigned", "impact": "feature",
                    "outputs": {"notes": {"state": "pending"}}}
        notes = {"state": "ready", "files": ["docs/developer/release-notes-0.2.0.md"]}
        updated = {**original, "target": "0.2.0", "outputs": {"notes": notes}}
        with (patch.object(trace, "last_release_records", return_value=("0.1.0", set())),
              patch.object(trace, "repo_file") as repo_file,
              patch.object(trace, "git", return_value=trace.json.dumps(original))):
            repo_file.return_value.read_text.side_effect = [
                '{"target":"0.2.0"}', trace.json.dumps(updated)
            ]
            self.assertEqual(trace.check_release_record_updates(
                BASE, [RELEASE_RECORD, RECORD], [RELEASE_RECORD], "0.2.0"), RELEASE_RECORD)

        updated["impact"] = "process"
        with (patch.object(trace, "last_release_records", return_value=("0.1.0", set())),
              patch.object(trace, "repo_file") as repo_file,
              patch.object(trace, "git", return_value=trace.json.dumps(original))):
            repo_file.return_value.read_text.side_effect = [
                '{"target":"0.2.0"}', trace.json.dumps(updated)
            ]
            with self.assertRaisesRegex(ValueError, "only set the target"):
                trace.check_release_record_updates(BASE, [RELEASE_RECORD, RECORD], [RELEASE_RECORD], "0.2.0")

    def test_release_assignment_rejects_published_records(self):
        with (patch.object(trace, "last_release_records", return_value=("0.1.0", {RECORD})),
              patch.object(trace, "repo_file") as repo_file):
            repo_file.return_value.read_text.return_value = '{"target":"0.2.0"}'
            with self.assertRaisesRegex(ValueError, "already present in the published 0.1.0 source"):
                trace.check_release_record_updates(BASE, [RELEASE_RECORD, RECORD], [RELEASE_RECORD], "0.2.0")

    def test_stable_bump_requires_release_record_even_when_only_one_record_changed(self):
        changes = f"{RECORD}\npom.xml"
        with (patch.object(trace, "parse_pom", return_value=trace.ET.fromstring(POM_020)),
              patch.object(trace, "git", side_effect=[changes, RECORD, BASE, POM_010])):
            with self.assertRaisesRegex(ValueError, "A stable version change must add"):
                trace.changed_records(BASE, CATALOG)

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
