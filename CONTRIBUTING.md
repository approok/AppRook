# Contributing to AppRook

AppRook is the open-source release of WiLabs, a Java platform that has run in production since 2020. The code has a long history, and the open-source project is new. This guide explains how changes are made today and how you can take part.

## How AppRook is developed

Most changes start as drafts written by AI coding agents. That's why many pull request branches start with `codex/`. We don't hide this, and we don't treat agent output as finished work:

1. **A maintainer decides the change.** Every change starts from an issue, a roadmap item or a maintainer's request. Agents don't pick their own work.
2. **An agent drafts it.** The draft includes code, tests, documentation and a delivery record (see below).
3. **CI checks it.** Every pull request to `main` runs these checks:
   - **Java checks:** builds the full reactor, runs the default test suite and runs the Hello World example on JDK 21 and JDK 25.
   - **Live SQL providers:** runs the provider tests against real databases when core, security, provider or build files change.
   - **AppRook delivery status:** validates the delivery record and the Maven versions.
4. **A human maintainer reviews it.** A person reads the diff, checks the behavior against how AppRook runs in production, asks for changes and merges. Nothing reaches `main` without a human maintainer's approval.

Contributions written by people go through the same checks and the same review. You don't need to use any particular tool.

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

Use JDK 21 or 25. Maven targets Java 21 on both JDKs, and CI runs the default test suite and live SQL checks on both. Check which JDK Maven is using with `mvn -version`, then run the default test suite from the repository root.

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

Add or update one [delivery record](.github/release-impact/release-trace.json) in `.github/release-impact/` for the pull request. Record the intended release or use `unassigned`. List the affected tests, examples, documentation, and packages, with file or link evidence. Give a reason for each output that needs no work and an owner for each open output. The **AppRook delivery status** check reports the record and Maven version checks on the pull request.

When the root POM changes to a stable release version, add a `release-<version>.json` record. The same pull request can assign earlier product records to that version and connect them to the prepared versioned release notes. The delivery check still validates the evidence in every changed record.

## Licensing

Submit work you have the right to contribute. Section 5 of the [Apache License, Version 2.0](LICENSE) describes the terms for contributions. If your change includes third-party code or assets, identify their source and version and preserve the applicable license and attribution notices.
