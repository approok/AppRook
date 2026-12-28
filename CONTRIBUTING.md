# Contributing to AppRook

AppRook is the open-source release of WiLabs, a Java platform that has run in production since 2020. The code has a long history, and the open-source project is new. This guide explains how changes are made today and how you can take part.

## How AppRook is developed

1. A change starts from an issue, roadmap item or maintainer request. Open a draft with the proposed change, relevant checks, documentation and a delivery record.
2. Draft pull requests get delivery and content checks. Changes limited to a small set of reactor modules can also get targeted Java 21 tests.
3. Mark the pull request ready when the scope and evidence are complete. A maintainer selects the next candidate with the `ci:merge-candidate` label. Keep one selected pull request per target branch. For code, GitHub tests the current test merge commit with Java 21, the reactor smoke test and the live groups selected by the complete change. Documentation and delivery-only changes use the content and delivery checks.
4. Read the `AppRook / merge-ready` result for the current run. Compare its pull request head, base, test merge SHA and run attempt before merging. A changed head or base needs a fresh result. A failed, cancelled, missing, or unexpectedly skipped required job blocks the candidate.

Use a new workflow run at attempt 1 for merge readiness. If any job was rerun, the maintainer managing the merge order removes and reapplies `ci:merge-candidate` to start a new run. Verify the new run ID, attempt 1 and the current candidate revisions before merging.

Maintainers make the merge decision. The Java 25 compatibility job continues to satisfy the existing branch rule during the transition. Switch the required protection only after the native merge-readiness workflow is present, has genuine current results and can be required from a trusted workflow source. Keep branch protection strict throughout.

On `main`, delivery checks report the actual integration ranges, including documentation, site and examples named in the delivery records. Missing attribution remains an error even if the full build passes. The current workflow uses full Java 21 verification for code changes because equivalent dependency and environment evidence is unavailable. Applicable live groups and scheduled fixtures still run.

The plan for 1.0 is in the [roadmap](ROADMAP.md).

## Ask a question or share an idea

Use [GitHub Discussions](https://github.com/approok/AppRook/discussions) for questions, ideas and things you've built. Issues are for bugs and concrete change requests.

## Make a first contribution

- Look for issues labeled `good first issue`. They are small and touch one module.
- Documentation fixes and runnable examples are as welcome as code.
- You can build and test a single module without running the whole suite. See the single-test command under [Build and test](#build-and-test).
- If you're unsure whether a change is wanted, ask in Discussions or on the issue before you start.

## Report a bug or suggest a change

Use GitHub Issues for bugs and feature requests. For a bug, include the affected AppRook version or commit, the module involved, your Java and Maven versions, and the expected and observed behavior. A small example or sanitized log helps maintainers reproduce the issue. For security vulnerabilities, follow the [security policy](SECURITY.md).

## Build and test

Use JDK 21 for the current verification workflow. Maven targets Java 21. Check which JDK Maven is using with `mvn -version`, then run the default test suite from the repository root.

```sh
mvn test
```

To run one test in a module and build its dependencies in the same Maven reactor, use the following pattern with the relevant module and test class.

```sh
mvn -pl approok-examples -am "-Dtest=DemoTelemetryProfileTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

See the [quickstart](README.md#quickstart) for a runnable example and the [SQL integration test guide](providers/docs/sql-integration-tests.md) for tests that use live databases.

## Open a pull request

1. Create a branch from the current `main` and open your pull request against `main`.
2. Describe the problem, the proposed behavior, and the modules affected. Link the related issue when there is one.
3. List the checks you ran and their results. Update relevant tests, examples, and documentation when behavior changes.
4. Describe any changes to public APIs, configuration, stored data, or communication between nodes. Include migration instructions for changes that require users to take action.

Add or update one [delivery record](.github/release-impact/release-trace.json) in `.github/release-impact/` for the pull request. Record the intended release or use `unassigned`. List the affected tests, examples, documentation, and packages, with file or link evidence. Give a reason for each output that needs no work and an owner for each open output. The delivery job reports the record and Maven version checks on the GitHub test merge commit.

When the root POM changes to a stable release version, add a `release-<version>.json` record. The same pull request can assign earlier product records to that version and connect them to the prepared versioned release notes. The delivery check still validates the evidence in every changed record.

For the 1.0.0 reactor, one batch can mark the eleven product records listed in `NOTES_100_RECORDS` in [Release Trace](scripts/release-trace.py) as documented. Change only `outputs.notes` from `pending` to `ready`. Summarize the change and cite the existing [1.0.0 release notes](docs/developer/release-notes-1.0.0.md) as the sole evidence. Leave the Kubernetes record and all other outputs unchanged.

The batch may also update `scripts/release-trace.py`, `scripts/test_release_trace.py` and `CONTRIBUTING.md`. All files must already exist. Keep the release notes themselves unchanged and preserve records from published releases. The batch closes when 1.0.0 ships.

## Licensing

Submit work you have the right to contribute. Section 5 of the [Apache License, Version 2.0](LICENSE) describes the terms for contributions. If your change includes third-party code or assets, identify their source and version and preserve the applicable license and attribution notices.
