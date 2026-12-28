"""Regression checks for the delivery gate."""

import importlib.util
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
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

    def test_stable_bump_still_dispatches_to_release_assignment(self):
        changes = f"{RECORD}\n{RELEASE_RECORD}\npom.xml"
        with (patch.object(trace, "parse_pom", return_value=trace.ET.fromstring(POM_020)),
              patch.object(trace, "git", side_effect=[changes, RELEASE_RECORD, BASE, POM_010]),
              patch.object(trace.Path, "is_file", return_value=True),
              patch.object(trace, "base_runtime_modules", return_value={DUCKDB_POM}),
              patch.object(trace, "check_release_record_updates", return_value=RELEASE_RECORD) as assign):
            paths, _, _ = trace.changed_records(BASE, CATALOG)
        assign.assert_called_once_with(BASE, [RECORD, RELEASE_RECORD], [RELEASE_RECORD], "0.2.0")
        self.assertEqual(paths, [RELEASE_RECORD, RECORD])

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


class NotesBatchTest(unittest.TestCase):
    def setUp(self):
        workspace = TemporaryDirectory()
        self.addCleanup(workspace.cleanup)
        self.root = Path(workspace.name)
        self.records = sorted(trace.NOTES_100_RECORDS)
        self.changes = self.records + sorted(trace.NOTES_100_SUPPORT)
        self.status = {}
        self.published = ("0.2.0", set())
        self.pom = "<project><version>1.0.0</version></project>"
        self.evidence = "AppRook 1.0.0 release notes"
        self.tracked = True
        self.original = {
            "impact": "feature", "target": "1.0.0", "owner": "Team",
            "outputs": {"notes": {"state": "pending", "owner": "Team", "note": "Document the change"},
                        "tests": {"state": "ready"}},
        }
        self.updated = deepcopy(self.original)
        self.updated["outputs"]["notes"] = {"state": "ready", "files": [trace.NOTES_100], "note": "Documented"}
        self.write("pom.xml", self.pom)
        self.write(trace.NOTES_100, self.evidence)
        for path in self.records:
            self.write(path, trace.json.dumps(self.updated))

    def write(self, path, content):
        dest = self.root / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_text(content, encoding="utf-8")

    def git(self, *args):
        if args == ("diff", "--name-only", f"{BASE}...HEAD"):
            return "\n".join(self.changes)
        if args == ("diff", "--name-only", "--diff-filter=A", f"{BASE}...HEAD"):
            return ""
        if args == ("merge-base", BASE, "HEAD"):
            return BASE
        if args == ("ls-tree", BASE, "--", trace.NOTES_100):
            return f"100644 blob {BASE}\t{trace.NOTES_100}" if self.tracked else ""
        if args == ("show", f"{BASE}:pom.xml"):
            return self.pom
        if args == ("show", f"{BASE}:{trace.NOTES_100}"):
            return self.evidence
        if args[0] == "show" and args[1].removeprefix(f"{BASE}:") in self.records:
            return trace.json.dumps(self.original)
        self.fail(f"Unexpected Git call {args}")

    def raw_diff(self, command, cwd):
        self.assertEqual(command, ["git", "diff", "--raw", "--no-renames", "-z", "--no-abbrev", BASE, "HEAD"])
        self.assertEqual(cwd, self.root)
        return "".join(f":100644 100644 {BASE} {'2' * 40} {self.status.get(p, 'M')}\0{p}\0"
                       for p in self.changes).encode("utf-8")

    def check(self):
        with (patch.object(trace, "ROOT", self.root), patch.object(trace, "git", side_effect=self.git),
              patch.object(trace.subprocess, "check_output", side_effect=self.raw_diff),
              patch.object(trace, "last_release_records", return_value=self.published),
              patch.object(trace, "base_runtime_modules", return_value={DUCKDB_POM})):
            return trace.changed_records(BASE, CATALOG)

    def test_existing_product_notes_with_or_without_support_files(self):
        self.assertEqual(len(self.records), 11)
        self.assertEqual(self.check(), (self.records, False, False))
        self.changes = self.records
        self.assertEqual(self.check(), (self.records, False, False))

    def test_final_support_path_keeps_trailing_space(self):
        self.changes = self.records + ["scripts/test_release_trace.py "]
        with self.assertRaisesRegex(ValueError, "only existing records"):
            self.check()

    def test_other_files_and_record_sets_are_rejected(self):
        for path in ("README.md", trace.NOTES_100, "approok-core/src/main/java/Example.java",
                     ".github/workflows/release-trace.yml", "scripts/other.py"):
            with self.subTest(path=path), self.assertRaisesRegex(ValueError, "only existing records"):
                self.changes = self.records + [path]
                self.check()
        other = trace.IMPACT + "kubernetes-reference.json"
        self.write(other, trace.json.dumps(self.updated))
        for changed in (self.records[:-1], self.records + [other], self.records[1:] + [other]):
            with self.subTest(paths=changed), self.assertRaisesRegex(ValueError, "eleven reviewed"):
                self.changes = changed
                self.check()

    def test_additions_deletions_and_renames_are_rejected(self):
        for status in ("A", "D", "R100", "T"):
            with self.subTest(status=status), self.assertRaisesRegex(ValueError, "only existing records"):
                self.status[self.records[0]] = status
                self.check()
        (self.root / self.records[0]).unlink()
        with self.assertRaisesRegex(ValueError, "Add or update one"):
            self.check()

    def test_published_history_is_preserved(self):
        self.published = ("0.2.0", {self.records[-1]})
        with self.assertRaisesRegex(ValueError, "already present"):
            self.check()
        self.published = ("1.0.0", set())
        with self.assertRaisesRegex(ValueError, "closed after publication"):
            self.check()

    def test_both_reactors_must_already_be_stable_100(self):
        self.write("pom.xml", POM_020)
        with self.assertRaisesRegex(ValueError, "existing 1.0.0 reactor"):
            self.check()
        self.write("pom.xml", self.pom)
        self.pom = POM_020
        with self.assertRaisesRegex(ValueError, "existing 1.0.0 reactor"):
            self.check()

    def test_original_target_impact_and_state(self):
        for key, value in (("target", "unassigned"), ("target", "1.0.1"), ("impact", "process")):
            with self.subTest(key=key, value=value), patch.dict(self.original, {key: value}):
                with self.assertRaisesRegex(ValueError, "1.0.0 product record"):
                    self.check()
        for state in ("ready", "blocked", "not-needed"):
            with self.subTest(state=state), self.assertRaisesRegex(ValueError, "only pending notes"):
                self.original["outputs"]["notes"]["state"] = state
                self.check()

    def test_other_fields_and_evidence_are_rejected(self):
        for key, value in (("target", "1.1.0"), ("owner", "Someone else"), ("impact", "process"),
                           ("outputs.tests.state", "pending"), ("outputs.notes.state", "pending"),
                           ("outputs.notes.state", "blocked"), ("outputs.notes.state", "not-needed"),
                           ("outputs.notes.files", []), ("outputs.notes.files", ["README.md"]),
                           ("outputs.notes.files", [trace.NOTES_100, "README.md"]),
                           ("outputs.notes.url", "https://example.org/"), ("outputs.notes.note", "")):
            with self.subTest(key=key, value=value), self.assertRaises(ValueError):
                changed = deepcopy(self.updated)
                obj = changed
                *parts, leaf = key.split(".")
                for part in parts:
                    obj = obj[part]
                obj[leaf] = value
                self.write(self.records[-1], trace.json.dumps(changed))
                self.check()

    def test_notes_must_exist_in_base_and_checkout(self):
        self.tracked = False
        with self.assertRaisesRegex(ValueError, "already exist"):
            self.check()
        self.tracked = True
        for text in ("", "Replaced evidence"):
            self.write(trace.NOTES_100, text)
            with self.assertRaisesRegex(ValueError, "nonempty and unchanged"):
                self.check()
        (self.root / trace.NOTES_100).unlink()
        with self.assertRaisesRegex(ValueError, "Missing or invalid file"):
            self.check()

    def test_duplicate_state_cannot_mask_a_second_change(self):
        raw = trace.json.dumps(self.updated).replace('"state": "ready"', '"state": "blocked", "state": "ready"')
        self.write(self.records[0], raw)
        with self.assertRaisesRegex(ValueError, "Duplicate fields"):
            self.check()


if __name__ == "__main__":
    unittest.main()
