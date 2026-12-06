# Contributing to AppRook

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
