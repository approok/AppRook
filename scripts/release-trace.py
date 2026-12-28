"""Read-only AppRook change, reactor and publication checks."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from hashlib import sha256
import json
from pathlib import Path
import re
import subprocess
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
from xml.etree import ElementTree as ET


ROOT = Path(__file__).resolve().parent.parent
IMPACT = ".github/release-impact/"
PILOT = "scripts/release-pilot/duckdb.json"
DUCKDB_CONSUMER = "scripts/release-pilot/duckdb-consumer/pom.xml"
GROUPS = {"com.approok", "com.approok.provider"}
INTERNAL = {"approok-examples", "approok-rabbitmq-example", "approok-test", "provider-integration-tests"}
STANDALONE_ADAPTERS = {("com.approok.provider", "provider-snowflake")}
CENTRAL = "https://repo.maven.apache.org/maven2"
OUTPUTS = {
    "code": "Code", "tests": "Tests", "catalog": "Package and module catalog",
    "guide": "User Guide (EN)", "how-to": "How-to (EN)", "api": "API and Javadoc",
    "configs": "Configs (EN)", "example": "Example application", "json": "Ready-to-run JSON",
    "site": "Website", "demo": "Demo", "notes": "Release notes", "migration": "Migration guide",
}
PROVIDER_OUTPUTS = set(OUTPUTS) - {"demo", "migration"}
LOCAL_OUTPUTS = set(OUTPUTS) - {"site", "demo", "notes", "migration"}
SHA = re.compile(r"[0-9a-f]{40}")
VERSION = re.compile(r"(?:0|[1-9][0-9]*)(?:\.(?:0|[1-9][0-9]*)){2}(?:-SNAPSHOT|-rc\.[1-9][0-9]*)?")


def field(node, name):
    return node.findtext(f"{{*}}{name}", "").strip() if node is not None else ""


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT).decode("utf-8").strip()


def repo_file(name):
    path = (ROOT / name).resolve()
    if Path(name).is_absolute() or not path.is_relative_to(ROOT) or not path.is_file():
        raise ValueError(f"Missing or invalid file: {name}")
    return path


def parse_pom(name):
    return ET.parse(repo_file(name)).getroot()


def project_models(extras=(), read_pom=parse_pom):
    paths = ["pom.xml"]
    models = {}
    for name in paths:
        if name in models:
            raise ValueError(f"Duplicate reactor module: {name}")
        model = read_pom(name)
        models[name] = model
        paths.extend((Path(name).parent / item.text.strip() / "pom.xml").as_posix()
                     for item in model.findall("{*}modules/{*}module"))
    for name in extras:
        models[name] = read_pom(name)
    return models


def app_dependencies(model):
    return [item for item in model.findall(".//{*}dependency")
            if field(item, "groupId") in GROUPS]


def interpolate(value, properties):
    seen = set()
    while (match := re.fullmatch(r"\$\{([^}]+)\}", value)) and match[1] in properties:
        if value in seen:
            break
        seen.add(value)
        value = properties[match[1]]
    return value


def check_versions(extras, tag):
    models = project_models(extras)
    root = models["pom.xml"]
    version = field(root, "version")
    issues = []
    if not VERSION.fullmatch(version):
        issues.append(f"Invalid root version: {version}")
    if tag and (tag != f"v{version}" or "-" in version):
        issues.append(f"Stable tag {tag} must match the root version {version}")
    parent_coordinates = (field(root, "groupId"), field(root, "artifactId"))
    catalog = {}
    for path, model in models.items():
        parent = model.find("{*}parent")
        parent_group = field(parent, "groupId")
        group = field(model, "groupId") or parent_group
        artifact = field(model, "artifactId")
        actual = field(model, "version") or field(parent, "version")
        if parent_group in GROUPS:
            if (parent_group, field(parent, "artifactId")) != parent_coordinates:
                issues.append(f"{path}: AppRook parent must be {':'.join(parent_coordinates)}")
            if field(parent, "version") != version:
                issues.append(f"{path}: parent version {field(parent, 'version')}, expected {version}")
        if path not in extras:
            if group not in GROUPS or actual != version or not re.fullmatch(r"[a-z][a-z0-9-]*", artifact):
                issues.append(f"{path}: module {group}:{artifact}:{actual}, expected AppRook {version}")
            if (group, artifact) in catalog:
                issues.append(f"{path}: duplicate module {group}:{artifact}")
            packaging = field(model, "packaging") or "jar"
            catalog[group, artifact] = (path, packaging)
        properties = {"project.version": actual, "pom.version": actual}
        for node in model.findall("{*}properties/*"):
            properties[node.tag.split("}")[-1]] = (node.text or "").strip()
        if "approok.version" in properties and properties["approok.version"] != version:
            issues.append(f"{path}: approok.version {properties['approok.version']}, expected {version}")
        for dep in app_dependencies(model):
            coordinate = (field(dep, "groupId"), field(dep, "artifactId"))
            resolved = interpolate(field(dep, "version"), properties)
            if resolved != version:
                issues.append(f"{path}: {':'.join(coordinate)} uses {resolved or '(unset)'}, expected {version}")
    for path, model in models.items():
        for dep in app_dependencies(model):
            coordinate = (field(dep, "groupId"), field(dep, "artifactId"))
            if coordinate not in catalog:
                issues.append(f"{path}: AppRook dependency is outside the reactor: {':'.join(coordinate)}")
    all_modules = {(field(dep, "groupId"), field(dep, "artifactId"))
                   for dep in models["approok-all/pom.xml"].findall("{*}dependencies/{*}dependency")
                   if field(dep, "scope") in {"", "compile", "runtime"}
                   and field(dep, "optional") != "true"}
    runtime = {coordinate for coordinate, (_, packaging) in catalog.items()
               if packaging == "jar" and coordinate[1] not in INTERNAL | {"approok-all"}}
    for coordinate in sorted(runtime - all_modules - STANDALONE_ADAPTERS):
        issues.append(f"approok-all/pom.xml: missing runtime dependency {':'.join(coordinate)}")
    for coordinate in sorted(all_modules & STANDALONE_ADAPTERS):
        issues.append(f"approok-all/pom.xml: standalone adapter must be declared separately: {':'.join(coordinate)}")
    return version, catalog, issues


def base_runtime_modules(base):
    models = project_models(read_pom=lambda name: ET.fromstring(git("show", f"{base}:{name}")))
    return {name for name, model in models.items()
            if (field(model, "packaging") or "jar") == "jar" and field(model, "artifactId") not in INTERNAL}


def last_release_records(base):
    tags = [tag for tag in git("tag", "--merged", base, "--list", "v*").splitlines()
            if VERSION.fullmatch(tag[1:]) and "-" not in tag]
    if not tags:
        return "", set()
    tag = max(tags, key=lambda name: tuple(map(int, name[1:].split("."))))
    commit = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}")
    version = field(ET.fromstring(git("show", f"{commit}:pom.xml")), "version")
    if tag != f"v{version}":
        raise ValueError(f"Previous release tag {tag} does not match the tagged POM version {version}")
    records = git("ls-tree", "-r", "--name-only", commit, "--", IMPACT).splitlines()
    return version, set(records)


def check_release_record_updates(base, records, added, version):
    release_record = f"{IMPACT}release-{version}.json"
    if release_record not in records or release_record not in added:
        raise ValueError(f"A stable version change must add {release_record}")
    if json.loads(repo_file(release_record).read_text(encoding="utf-8"))["target"] != version:
        raise ValueError(f"{release_record}: release target must match {version}")
    previous, published_records = last_release_records(base)
    if previous and tuple(map(int, version.split("."))) <= tuple(map(int, previous.split("."))):
        raise ValueError(f"Release version {version} must follow the published version {previous}")
    for path in records:
        if path == release_record:
            continue
        if path in published_records:
            raise ValueError(f"{path}: already present in the published {previous} source")
        original = json.loads(git("show", f"{base}:{path}"))
        updated = json.loads(repo_file(path).read_text(encoding="utf-8"))
        if (original["impact"] == "process" or original["target"] not in {previous, version, "unassigned"}
                or updated["target"] != version):
            raise ValueError(f"{path}: only product records can be assigned to {version}")
        original["target"] = version
        old_notes = original["outputs"]["notes"]
        new_notes = updated["outputs"]["notes"]
        if (old_notes["state"] in {"pending", "ready"} and new_notes["state"] == "ready"
                and f"docs/developer/release-notes-{version}.md" in new_notes.get("files", [])):
            original["outputs"]["notes"] = new_notes
        if original != updated:
            raise ValueError(f"{path}: release assignment may only set the target and prepared release notes")
    return release_record


# The 1.0.0 reactor was already stable when these release notes were prepared.
NOTES_100 = "docs/developer/release-notes-1.0.0.md"
NOTES_100_RECORDS = {f"{IMPACT}{name}.json" for name in (
    "cache-config-approok-name", "cluster-tcp-discovery-mtls", "cors-explicit-origins",
    "deployment-security-profile", "management-ui-foundation", "mongodb-tls-options",
    "quickstart-loopback", "rest-request-body-limit", "security-profiles",
    "snapshot-version-alignment", "tls-store-passwords",
)}
NOTES_100_SUPPORT = {"scripts/release-trace.py", "scripts/test_release_trace.py", "CONTRIBUTING.md"}


def check_notes_batch(base, records):
    def unique_fields(pairs):
        fields = dict(pairs)
        if len(fields) != len(pairs):
            raise ValueError("Duplicate fields in a release notes record")
        return fields

    if set(records) != NOTES_100_RECORDS:
        raise ValueError("A notes batch must cover exactly the eleven reviewed 1.0.0 records")
    # Keep path whitespace intact and expose both sides of moves as separate changes.
    raw = subprocess.check_output(
        ["git", "diff", "--raw", "--no-renames", "-z", "--no-abbrev", base, "HEAD"], cwd=ROOT)
    fields = raw.decode("utf-8").split("\0")
    if fields.pop() or not fields or len(fields) % 2:
        raise ValueError("Expected NUL-terminated status and path pairs for the notes batch")
    for index in range(0, len(fields), 2):
        status, path = fields[index:index + 2]
        if (path not in NOTES_100_RECORDS | NOTES_100_SUPPORT
                or not re.fullmatch(r":100644 100644 [0-9a-f]{40} [0-9a-f]{40} M", status)):
            raise ValueError(f"{path}: only existing records and release trace support files may change")

    if (field(parse_pom("pom.xml"), "version") != "1.0.0"
            or field(ET.fromstring(git("show", f"{base}:pom.xml")), "version") != "1.0.0"):
        raise ValueError("A notes batch requires the existing 1.0.0 reactor")
    previous, published = last_release_records(base)
    if previous and tuple(map(int, previous.split("."))) >= (1, 0, 0):
        raise ValueError("The 1.0.0 notes batch is closed after publication")
    if not git("ls-tree", base, "--", NOTES_100).startswith("100644 blob "):
        raise ValueError(f"{NOTES_100} must already exist in the PR base")
    evidence = repo_file(NOTES_100).read_text(encoding="utf-8").strip()
    if not evidence or evidence != git("show", f"{base}:{NOTES_100}"):
        raise ValueError(f"{NOTES_100} must be nonempty and unchanged")

    for path in records:
        if path in published:
            raise ValueError(f"{path}: already present in the published {previous} source")
        original = json.loads(git("show", f"{base}:{path}"), object_pairs_hook=unique_fields)
        updated = json.loads(repo_file(path).read_text(encoding="utf-8"), object_pairs_hook=unique_fields)
        if original["target"] != "1.0.0" or original["impact"] not in {"internal", "feature", "provider"}:
            raise ValueError(f"{path}: expected an existing 1.0.0 product record")
        old = original["outputs"].pop("notes")
        new = updated["outputs"].pop("notes")
        if (set(old) != {"state", "note", "owner"} or old["state"] != "pending" or new["state"] != "ready"
                or set(new) != {"state", "note", "files"} or new["files"] != [NOTES_100]):
            raise ValueError(f"{path}: only pending notes can become ready with {NOTES_100}")
        text_field(new, "note")
        if original != updated:
            raise ValueError(f"{path}: only outputs.notes may change")


def changed_records(base, catalog):
    if not SHA.fullmatch(base):
        raise ValueError("PR base must be a full commit SHA")
    changes = git("diff", "--name-only", f"{base}...HEAD").splitlines()
    records = [name for name in changes if name.startswith(IMPACT) and name.endswith(".json")]
    active = [name for name in records if (ROOT / name).is_file()]
    if not records or len(active) != len(records):
        raise ValueError(f"Add or update one {IMPACT}<change>.json entry in this PR")
    added = git("diff", "--name-only", "--diff-filter=A", f"{base}...HEAD").splitlines()
    merge_base = git("merge-base", base, "HEAD")
    release_record = active[0]
    version = field(parse_pom("pom.xml"), "version") if "pom.xml" in changes else ""
    if (VERSION.fullmatch(version) and "-" not in version
            and version != field(ET.fromstring(git("show", f"{merge_base}:pom.xml")), "version")):
        release_record = check_release_record_updates(merge_base, active, added, version)
    elif len(active) != 1:
        check_notes_batch(merge_base, active)
    before = base_runtime_modules(merge_base)
    after = {path for (_, artifact), (path, packaging) in catalog.items()
             if packaging == "jar" and artifact not in INTERNAL}
    new_provider = any(re.fullmatch(r"providers/provider-[^/]+/pom\.xml", name)
                       for name in set(added) | (after - before))
    runtime_paths = tuple(f"{Path(path).parent.as_posix()}/src/main/" for path in before | after)
    runtime = before != after or any(name.startswith(runtime_paths) for name in changes)
    return [release_record, *(name for name in active if name != release_record)], new_provider, runtime


def text_field(data, key):
    value = data.get(key)
    if not isinstance(value, str) or not value.strip():
        raise ValueError(f"Missing text field: {key}")
    return value


def check_record(filename, new_provider=False, runtime=False, historical=False, verify_files=True):
    record = json.loads(repo_file(filename).read_text(encoding="utf-8"))
    record["file"] = filename
    for key in ("change", "owner", "next", "impact", "semver", "target"):
        text_field(record, key)
    if record["impact"] not in {"internal", "feature", "provider", "process"}:
        raise ValueError("Unknown impact")
    if record["semver"] not in {"none", "patch", "minor", "major"}:
        raise ValueError("Unknown SemVer impact")
    if "pr" in record and not public_url(record["pr"]):
        raise ValueError("PR evidence requires an HTTP(S) URL")
    outputs = record["outputs"]
    if set(outputs) != set(OUTPUTS):
        raise ValueError(f"Address all outputs: {', '.join(OUTPUTS)}")
    if not historical and record["target"] != "unassigned" and not VERSION.fullmatch(record["target"]):
        raise ValueError("Target must be a release version or unassigned")
    errors = []
    if new_provider and record["impact"] != "provider":
        errors.append("Adding a provider requires provider impact")
    if runtime and record["impact"] == "process":
        errors.append("Runtime changes need product impact")
    required = {"internal": {"code", "tests"}, "feature": {"code", "tests", "notes"},
                "provider": PROVIDER_OUTPUTS, "process": set()}[record["impact"]]
    if record["impact"] == "provider" and record["semver"] not in {"minor", "major"}:
        errors.append("A new provider requires minor or major impact")
    if record["impact"] != "process" and record["semver"] == "none":
        errors.append("Set the highest SemVer impact for a product change")
    if record["semver"] == "major":
        required = required | {"migration", "notes"}
    for key, value in outputs.items():
        state = text_field(value, "state")
        text_field(value, "note")
        files = value.get("files", [])
        if not isinstance(files, list) or any(not isinstance(name, str) for name in files):
            raise ValueError(f"{key}: files must be a list of repository paths")
        if state not in {"ready", "pending", "blocked", "not-needed"}:
            raise ValueError(f"{key}: unknown state {state}")
        if state in {"pending", "blocked"}:
            text_field(value, "owner")
        if "url" in value and not public_url(value["url"]):
            raise ValueError(f"{key}: evidence requires an HTTP(S) URL")
        if key in required and state == "not-needed":
            errors.append(f"{OUTPUTS[key]} requires delivery")
        if key in required & LOCAL_OUTPUTS and state in {"pending", "blocked"}:
            errors.append(f"{OUTPUTS[key]} is {state}: {value['note']}")
        if verify_files:
            for name in files:
                try:
                    path = repo_file(name)
                    if key == "json":
                        json.loads(path.read_text(encoding="utf-8"))
                except (OSError, ValueError) as error:
                    value.update(state="blocked", owner=value.get("owner") or record["owner"])
                    value["note"] = f"{value['note']} ({error})"
                    errors.append(f"{OUTPUTS[key]} has missing or invalid evidence {name}")
        if state == "ready" and key in LOCAL_OUTPUTS and not files:
            errors.append(f"{OUTPUTS[key]} requires file evidence")
        if state == "ready" and key not in LOCAL_OUTPUTS and not (files or value.get("url")):
            errors.append(f"{OUTPUTS[key]} requires evidence")
    return record, errors


def candidate_records(records, version):
    selected = []
    errors = []
    for record in records:
        if record["target"] == version:
            selected.append(record)
        elif record["impact"] != "process":
            errors.append(f"{record['change']}: included product change targets {record['target']}, expected {version}")
    if not selected:
        errors.append("No change records target this candidate")
    return selected, errors


def candidate_paths(release_base):
    if not release_base:
        return sorted(path.relative_to(ROOT).as_posix() for path in (ROOT / IMPACT).glob("*.json"))
    if not SHA.fullmatch(release_base) or git("merge-base", release_base, "HEAD") != release_base:
        raise ValueError("Prior release SHA must be an ancestor of the candidate")
    changed = git("diff", "--name-only", release_base, "HEAD", "--", IMPACT).splitlines()
    paths = [path for path in changed if path.endswith(".json")]
    missing = [path for path in paths if not (ROOT / path).is_file()]
    if missing:
        raise ValueError(f"Change records removed after the prior release: {', '.join(missing)}")
    return paths


def status(url):
    try:
        # GET is also supported by artifact stores that reject HEAD.
        with urlopen(Request(url, headers={"User-Agent": "AppRook-release-trace"}), timeout=12) as response:
            return response.status if response.geturl() == url else "redirected"
    except HTTPError as error:
        return error.code
    except (TimeoutError, URLError):
        return "unreachable"


def central_row(task):
    (group, artifact), packaging, version = task
    stem = f"{CENTRAL}/{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}"
    suffixes = (".pom",) if packaging == "pom" else (".pom", ".jar", "-sources.jar", "-javadoc.jar")
    urls = [stem + suffix for suffix in suffixes]
    checks = [(url, status(url)) for url in urls]
    codes = [code for _, code in checks]
    if all(code == 200 for code in codes):
        result = "archives available"
    elif all(code == 404 for code in codes):
        result = "missing"
    elif all(code in {200, 404} for code in codes):
        result = "partial"
    else:
        result = "unverified"
    return f"{group}:{artifact}:{version}", result, checks


def public_url(value):
    return isinstance(value, str) and re.fullmatch(r"https?://[A-Za-z0-9.:/_?&=%+#~-]+", value)


def verify_site(manifest_url, version, tag, site_commit):
    if (not public_url(manifest_url) or not manifest_url.startswith("https://")
            or not manifest_url.endswith(f"/docs/{version}/release-manifest.json")
            or not tag or not site_commit or not SHA.fullmatch(site_commit)):
        raise ValueError("Site evidence requires an HTTPS manifest, stable tag and full site commit")
    source_commit = git("rev-parse", f"refs/tags/{tag}^{{commit}}")
    if source_commit != git("rev-parse", "HEAD"):
        raise ValueError("The checked out commit must be the stable tag target")

    def download(url):
        with urlopen(Request(url, headers={"Cache-Control": "no-cache"}), timeout=12) as response:
            if response.status != 200 or response.geturl() != url:
                raise ValueError(f"Unexpected site response: {url}")
            data = response.read(8_000_001)
            if len(data) > 8_000_000:
                raise ValueError(f"Site response too large: {url}")
            return data

    manifest = json.loads(download(manifest_url))
    values = (manifest["version"], manifest["tag"], manifest["source_commit"], manifest["site_commit"])
    if values != (version, tag, source_commit, site_commit):
        raise ValueError("Live manifest version, tag, source commit or site commit differs")
    base = manifest_url.removesuffix(f"/docs/{version}/release-manifest.json")
    files = manifest["sha256"]
    for path in (f"/docs/{version}/index.html", f"/javadoc/{version}/index.html"):
        if sha256(download(base + path)).hexdigest() != files[path]:
            raise ValueError(f"Live site content hash differs: {base}{path}")
    return [(manifest_url, "version, source tag and site commit match"),
            (f"{base}/docs/{version}/", "guide index hash matches"),
            (f"{base}/javadoc/{version}/", "Javadoc index hash matches")]


def safe(value):
    return str(value).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace(
        "|", "&#124;").replace("`", "&#96;").replace("[", "&#91;").replace("]", "&#93;").replace("\n", " ")


def report(args, version, catalog, records, errors, central, site):
    head = git("rev-parse", "HEAD")
    now = datetime.now(timezone.utc).isoformat(timespec="seconds")
    lines = ["# AppRook delivery status", "", f"**Reactor** `{safe(version)}` · {len(catalog)} Maven projects",
             f"**Result** {'Blocked' if errors else 'Impact and version checks passed'}",
             f"**Checked commit** `{head}` · {now}"]
    if args.base:
        lines.append(f"**PR base** `{args.base}`")
    if args.release_base:
        lines.append(f"**Prior release** `{safe(args.release_base)}`")
    for title, url in (("Change / PR", args.change_url), ("Checks and evidence", args.run_url)):
        if url and urlsplit(url).hostname == "github.com" and re.fullmatch(r"https://[A-Za-z0-9./_-]+", url):
            lines.append(f"[{title}]({url})")
    if records and not args.base and not args.pilot:
        lines += ["", "## Tracked changes", "",
                  "| Change record | Target | Owner | Outstanding outputs | Next |",
                  "|---|---|---|---|---|"]
        for record in records:
            open_outputs = ", ".join(OUTPUTS[key] for key, row in record["outputs"].items()
                                     if row["state"] in {"pending", "blocked"})
            link = record.get("pr") or f"{args.repository_url}/blob/{head}/{record['file']}"
            change = f"[{safe(record['change'])}]({link})" if public_url(link) else safe(record["change"])
            lines.append(f"| {change} | {safe(record['target'])} | {safe(record['owner'])} | "
                         f"{safe(open_outputs or 'None recorded')} | {safe(record['next'])} |")
        records = []
    for record in records:
        lines += ["", f"## {safe(record['change'])}", "",
                  f"**Owner** {safe(record['owner'])} · **Next** {safe(record['next'])}",
                  f"**Impact** {safe(record['impact'])} · **SemVer** {safe(record['semver'])} · "
                  f"**Target** {safe(record['target'])}"]
        if record.get("source"):
            lines.append(f"**Change source** {safe(record['source'])}")
        lines += ["", "| Output | State | Evidence or next action | Owner |", "|---|---|---|---|"]
        for key, name in OUTPUTS.items():
            row = record["outputs"][key]
            files = ", ".join(f"`{safe(path)}`" for path in row.get("files", []))
            link = f" [Evidence]({row['url']})" if row.get("url") else ""
            lines.append(f"| {name} | {row['state']} | {safe(row['note'])} {files}{link} | "
                         f"{safe(row.get('owner', record['owner']))} |")
    if errors:
        lines += ["", "## Blocking checks", ""] + [f"- {safe(error)}" for error in errors]
    lines += ["", "## Maven Central", ""]
    if central:
        lines += ["| Coordinate | Result | Public archive evidence |", "|---|---|---|"]
        for gav, result, evidence in central:
            links = " · ".join(f"[{url.rsplit('/', 1)[-1]} · {code}]({url})" for url, code in evidence)
            lines.append(f"| `{gav}` | {result} | {links} |")
        lines += ["", "Archive access records HTTP status. A clean independent Maven consumer is "
                  "required before marking a release consumable."]
    else:
        lines.append("Public archive access was not checked in this run.")
    if args.site_manifest:
        lines += ["", "## Live website", ""]
        lines += [f"- [{description}]({url})" for url, description in site] or ["- Site proof failed."]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    records = parser.add_mutually_exclusive_group()
    records.add_argument("--base", help="PR base SHA for an impact check")
    records.add_argument("--pilot", action="store_true", help="Check the historical DuckDB change")
    records.add_argument("--candidate", help="Check preparation for an intended stable version")
    parser.add_argument("--release-base", help="Prior verified release commit for candidate selection")
    parser.add_argument("--consumer-pom", action="append", default=[], help="Repository-relative consumer POM")
    parser.add_argument("--tag", help="Check a stable tag against the reactor")
    parser.add_argument("--central", action="store_true", help="Check candidate archives on public Maven Central")
    parser.add_argument("--require-central", action="store_true", help="Fail if any candidate archives are unavailable")
    parser.add_argument("--site-manifest", help="Verify the live HTTPS manifest and versioned pages")
    parser.add_argument("--site-commit", help="Expected full commit SHA of the deployed site")
    parser.add_argument("--change-url")
    parser.add_argument("--run-url")
    parser.add_argument("--repository-url", default="")
    parser.add_argument("--report", type=Path)
    args = parser.parse_args()
    if args.release_base and args.candidate is None:
        parser.error("--release-base requires --candidate")
    records, errors, central, site = [], [], [], []
    version, catalog = "unverified", {}
    try:
        extras = list(dict.fromkeys(args.consumer_pom + ([DUCKDB_CONSUMER] if args.pilot else [])))
        version, catalog, issues = check_versions(extras, args.tag)
        errors.extend(issues)
        paths, provider, runtime = changed_records(args.base, catalog) if args.base else ([], False, False)
        for index, path in enumerate([PILOT] if args.pilot else paths):
            record, issues = check_record(path, provider and index == 0, runtime and index == 0, args.pilot)
            records.append(record)
            errors.extend(issues)
        if not args.pilot and not args.base:
            for path in candidate_paths(args.release_base):
                record, _ = check_record(path, verify_files=False)
                records.append(record)
        if args.candidate is not None:
            selected, issues = candidate_records(records, args.candidate)
            errors.extend(issues)
            records = []
            for summary in selected:
                record, issues = check_record(summary["file"])
                records.append(record)
                errors.extend(issues)
                for key, row in record["outputs"].items():
                    if row["state"] in {"blocked", "pending"}:
                        errors.append(f"{record['change']}: {OUTPUTS[key]} is {row['state']} ({row['owner']})")
            if args.candidate != version or "-" in version:
                errors.append(f"Candidate {args.candidate or '(unset)'} must match the stable-form reactor version {version}")
        if (args.central or args.require_central) and VERSION.fullmatch(version) and "-" not in version:
            tasks = [(ga, packaging, version) for ga, (_, packaging) in sorted(catalog.items())
                     if ga[1] not in INTERNAL]
            with ThreadPoolExecutor(max_workers=8) as pool:
                central = list(pool.map(central_row, tasks))
        if args.require_central and (not central or any(row[1] != "archives available" for row in central)):
            errors.append("Public Maven Central does not serve every required archive")
    except (KeyError, TypeError, ValueError, OSError, ET.ParseError, subprocess.CalledProcessError) as error:
        errors.append(str(error))
    if args.site_manifest and version != "unverified":
        try:
            site = verify_site(args.site_manifest, version, args.tag, args.site_commit)
        except (KeyError, TypeError, ValueError, OSError, subprocess.CalledProcessError) as error:
            errors.append(f"Site proof: {error}")
    output = report(args, version, catalog, records, errors, central, site)
    if args.report:
        args.report.write_text(output, encoding="utf-8")
    else:
        print(output, end="")
    return 1 if errors else 0


if __name__ == "__main__":
    raise SystemExit(main())
