"""Validate each attributable pull request in a protected main push."""

import json
import os
import re
import subprocess
import sys
from pathlib import Path
from tempfile import TemporaryDirectory
from urllib.request import Request, urlopen

SHA = re.compile(r"[0-9a-f]{40}")
REPOSITORY = re.compile(r"[\w.-]+/[\w.-]+")


def git(*args):
    return subprocess.check_output(["git", *args], text=True).strip()


def associated(repo, sha, token):
    url = f"https://api.github.com/repos/{repo}/commits/{sha}/pulls?per_page=100"
    request = Request(url, headers={
        "Authorization": f"Bearer {token}",
        "Accept": "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
    })
    with urlopen(request, timeout=25) as response:
        if 'rel="next"' in response.headers.get("Link", ""):
            raise ValueError(f"Ambiguous associations for {sha}")
        items = json.load(response)
    pulls = [item for item in items
             if item["merged_at"] and item["base"]["ref"] == "main"
             and item["base"]["repo"]["full_name"].casefold() == repo.casefold()]
    if len(pulls) > 1:
        raise ValueError(f"More than one merged main PR is associated with {sha}")
    return pulls[0] if pulls else None


def integrations(before, head, repo, token):
    expected_parent = before
    groups = []
    for sha in git("rev-list", "--first-parent", "--reverse", f"{before}..{head}").splitlines():
        parents = git("rev-list", "--parents", "-n", "1", sha).split()[1:]
        if not parents or parents[0] != expected_parent:
            raise ValueError("The push does not form a contiguous first-parent range.")
        pull = associated(repo, sha, token)
        if pull is None:
            raise ValueError(f"No merged main PR is associated with {sha}")
        if groups and groups[-1][0]["number"] == pull["number"]:
            groups[-1][2].append((sha, parents))
        else:
            groups.append((pull, expected_parent, [(sha, parents)]))
        expected_parent = sha
    if not groups or expected_parent != head:
        raise ValueError("The push could not be fully attributed to pull requests.")

    seen = set()
    for index, (pull, start, commits) in enumerate(groups):
        last, parents = commits[-1]
        number = pull["number"]
        if number in seen or pull["merge_commit_sha"] != last:
            raise ValueError(f"Cannot identify a complete integration for PR #{number}")
        if len(parents) == 2:
            if len(commits) != 1 or parents[1] != pull["head"]["sha"]:
                raise ValueError(f"Merge parents do not match PR #{number}")
        elif any(len(pair[1]) != 1 for pair in commits):
            raise ValueError(f"Unsupported integration history for PR #{number}")
        elif index == 0:
            preceding = associated(repo, start, token)
            if preceding and preceding["number"] == number:
                raise ValueError(f"The push starts inside PR #{number}'s integration")
        seen.add(number)
        yield number, start, last


def main():
    before = os.environ["PUSH_BEFORE"]
    head = os.environ["GITHUB_SHA"]
    repo = os.environ["GITHUB_REPOSITORY"]
    token = os.environ.pop("GH_TOKEN")
    if not all(SHA.fullmatch(sha) and sha != "0" * 40 for sha in (before, head)):
        raise SystemExit("A verified before and after revision is required for delivery attribution.")
    if not REPOSITORY.fullmatch(repo) or git("rev-parse", "HEAD") != head:
        raise SystemExit("The checkout does not match the main push.")
    try:
        ranges = list(integrations(before, head, repo, token))
    except (ValueError, OSError, subprocess.CalledProcessError, KeyError) as exc:
        print(f"Delivery attribution is unresolved: {exc}", file=sys.stderr)
        return 1

    root = Path.cwd()
    repo_url = f"https://github.com/{repo}"
    reports = root / "main-delivery"
    reports.mkdir(exist_ok=True)
    failed = False
    for number, start, end in ranges:
        print(f"PR #{number}: {start}..{end}", flush=True)
        with TemporaryDirectory() as folder:
            checkout = Path(folder, "source")
            git("worktree", "add", "--detach", str(checkout), end)
            try:
                result = subprocess.run([
                    sys.executable, "-B", "scripts/release-trace.py",
                    "--base", start, "--repository-url", repo_url,
                    "--change-url", f"{repo_url}/pull/{number}",
                    "--report", str(reports / f"pr-{number}.md"),
                ], cwd=checkout, check=False)
                failed |= result.returncode != 0
                docs = subprocess.run([
                    "pwsh", "-NoProfile", "-File", "scripts/check-developer-docs.ps1",
                    "-Base", start,
                ], cwd=checkout, check=False)
                failed |= docs.returncode != 0
            finally:
                git("worktree", "remove", str(checkout))
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
