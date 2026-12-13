"""Select GitHub Actions jobs from a verified Git comparison."""

import argparse
import fnmatch
import re
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path, PurePosixPath

SHA = re.compile(r"[0-9a-f]{40}")
MODULE = re.compile(r"[A-Za-z0-9_./-]+")
GROUPS = {
    "sql": ("providers/**",),
    "data_sources": (
        "providers/provider-core/**", "providers/provider-cassandra/**",
        "providers/provider-clickhouse/**", "providers/provider-cockroachdb/**",
        "providers/provider/**", "providers/scripts/test-data-source.ps1",
    ),
    "log_stores": (
        "approok-log/**", "approok-web/**", "providers/provider-core/**",
        "providers/provider-mongodb/**", "providers/provider-couchbase/**", "providers/provider/**",
        "providers/scripts/setup-couchbase.ps1", "providers/scripts/test-log-store.ps1",
    ),
    "redis_valkey": (
        "providers/provider-core/**", "providers/provider-redis/**", "providers/provider/**",
        "providers/provider-integration-tests/**", "providers/scripts/test-redis-valkey.ps1",
    ),
    "search_storage": (
        "providers/provider-core/**", "providers/provider-elasticsearch/**", "providers/provider-s3/**",
        "providers/provider/**", "providers/provider-integration-tests/**",
        "providers/scripts/test-search-storage.ps1",
    ),
    "duckdb": ("providers/provider-duckdb/**", "scripts/release-pilot/**"),
}
SHARED = (
    "pom.xml", ".mvn/**", ".github/workflows/**", ".github/actions/**",
    "approok-core/**", "approok-security/**", "approok-auth/**",
    "approok-cipher-app/**", "scripts/ci_*.py",
    "scripts/release-trace.py", "scripts/test_release_trace.py", "scripts/ci_maven.sh",
    "providers/provider-integration-tests/**",
)
DOC_SUFFIXES = {".md", ".rst", ".adoc"}
DOC_ASSETS = {".png", ".svg", ".jpg", ".jpeg", ".gif", ".webp"}


def git(*args):
    return subprocess.check_output(["git", *args])


def matches(path, patterns):
    return any(fnmatch.fnmatchcase(path, pattern) for pattern in patterns)


def documentation(path):
    if matches(path, SHARED):
        return False
    suffix = PurePosixPath(path).suffix.lower()
    return (path.startswith(".github/release-impact/") and suffix == ".json"
            or suffix in DOC_SUFFIXES
            or path.startswith("docs/") and suffix in DOC_ASSETS)


def changed_paths(base, head):
    # A rename is evaluated as a deletion and addition. NUL separates literal paths.
    names = git("diff", "--no-renames", "--name-only", "-z", base, head)
    return sorted(set(part.decode("utf-8") for part in names.split(b"\0") if part))


def reactor_modules():
    modules = set()
    pending = [PurePosixPath(".")]
    while pending:
        module = pending.pop()
        if module in modules:
            raise ValueError(f"Repeated reactor module: {module}")
        modules.add(module)
        pom = ET.parse(Path(module, "pom.xml")).getroot()
        for node in pom.findall("{*}modules/{*}module"):
            text = (node.text or "").strip()
            child = module / text
            if not MODULE.fullmatch(text) or child.is_absolute() or ".." in child.parts:
                raise ValueError(f"Unsupported reactor module: {text}")
            pending.append(child)
    modules.discard(PurePosixPath("."))
    return sorted(modules, key=lambda item: (-len(item.parts), str(item)))


def scoped_modules(paths, modules):
    selection = set()
    for path in paths:
        if documentation(path):
            continue
        part = PurePosixPath(path)
        module = next((m for m in modules if m in part.parents), None)
        if module is None:
            return ""
        selection.add(str(module))
    return ",".join(sorted(selection)) if 0 < len(selection) <= 4 else ""


def emit(key, value, output):
    with Path(output).open("a", encoding="utf-8") as file:
        file.write(f"{key}={value}\n")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", required=True)
    parser.add_argument("--head", required=True)
    parser.add_argument("--pr-head")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()

    if not SHA.fullmatch(args.head) or git("rev-parse", "HEAD").decode().strip() != args.head:
        raise SystemExit("The checkout does not match the workflow revision.")
    if args.pr_head is not None:
        if not SHA.fullmatch(args.base) or not SHA.fullmatch(args.pr_head):
            raise SystemExit("Missing or invalid PR revision.")
        parents = git("rev-list", "--parents", "-n", "1", args.head).decode().split()
        if parents != [args.head, args.base, args.pr_head]:
            raise SystemExit("The test merge commit no longer matches the PR base and head.")

    try:
        if not SHA.fullmatch(args.base) or args.base == "0" * 40:
            raise ValueError("The before SHA is unavailable.")
        git("merge-base", "--is-ancestor", args.base, args.head)
        paths = changed_paths(args.base, args.head)
    except (ValueError, UnicodeError, subprocess.CalledProcessError) as exc:
        if args.pr_head is not None:
            raise SystemExit(f"Could not classify the pull request: {exc}") from exc
        print(f"Main comparison unavailable. Full verification selected: {exc}")
        paths = None

    content = paths is not None and bool(paths) and all(documentation(path) for path in paths)
    shared = paths is None or not paths or any(matches(path, SHARED) for path in paths)
    draft = ""
    if args.pr_head is not None and not content and not shared:
        try:
            draft = scoped_modules(paths, reactor_modules())
        except (ValueError, ET.ParseError, OSError):
            print("Draft module selection unavailable. Full verification remains required.")
    emit("content_only", str(content).lower(), args.output)
    emit("draft_modules", draft, args.output)
    for name, patterns in GROUPS.items():
        selected = not content and (shared or any(matches(path, patterns) for path in paths))
        emit(name, str(selected).lower(), args.output)
        print(f"{name}: {'selected' if selected else 'outside the changed paths'}")


if __name__ == "__main__":
    main()
