# Verify BigQuery and Snowflake on Java 21

Choose one provider per run. A successful run reports **2/2** for that provider on Java 21. One test starts with an empty pool and the other with a prefilled pool. Both use a single connection. The tests select literal values, bind the lower bound `2`, and expect one row per page with IDs `2` and `3`. Snowflake also checks the session user, role, warehouse, database and schema.

The tests wait for the result **and** the cleanup notification for each checkout. After the final page they borrow the connection, close the pool, then return the lease so a physical JDBC close failure reaches the test. A completion line certifies the JDBC return and zero remaining leases. Remote session expiry is managed by the service.

Normal Maven builds run loopback and in-memory tests. The live tests require an explicit selection and a dedicated account. Never run them on untrusted source. A live query can consume quota or credits and appear in service history.

## Before supplying account data

The test account owner authorizes the project or warehouse, identity, region, budget and source commit. Verify the full commit ID through a trusted channel. Inspect the source and executable build inputs, including the runner, JDK, Maven distribution, settings, plugins and JDBC dependencies. Do this before invoking any checkout script. The runner cannot establish trust in its own code.

Use a fresh, dedicated clone of `https://github.com/approok/AppRook.git` in a private directory. Use an account and machine that no other job can write to. Keep all account files outside the checkout. Do not reuse a development checkout. The first run rejects modified, untracked and ignored files, including generated targets. Verify the top level, fetch URL, exact commit and clean status before loading credentials.

```sh
git rev-parse --show-toplevel
git remote get-url --all origin
git rev-parse --verify 'HEAD^{commit}'
git status --porcelain=v1 --untracked-files=all --ignored
```

Use PowerShell 7.5 or newer, a complete JDK 21 in `JAVA_HOME` and Apache Maven 3.10.0 in `MAVEN_HOME`. Use a stock distribution without core extensions. The runner launches Maven through the distribution's Java entry point, with private settings and a fresh dependency directory. The first phase resolves dependencies and runs the local JDBC and pool checks with no account inputs in the child. The live phase uses Maven offline mode. JDBC still needs outbound access to the approved services.

- **Linux** requires a 64-bit process, local storage (ext4, XFS, Btrfs, tmpfs, OverlayFS or ZFS), Python 3 at `/usr/bin/python3` with process descriptor support, a kernel with `statx` and child subreapers, and a mounted `/proc`. Set `umask 077` before cloning or creating fixtures. Use mode `0700` for private directories and `0600` or stricter for account files.
- **Windows** requires a 64-bit process and job object support. Create the parent with an owner-only ACL inherited by files and directories **before** cloning. Use the same protection for the directory that holds external account files. Use Git for Windows with normal CRLF checkout conversion.

Keep source directories, reports and credentials on local storage. Use ordinary files owned by the test user. Links, junctions, shared access and multiple hard links are rejected. The account owner must check provenance and every destination before use. Do not accept a copied configuration from a pull request, an unknown download or another user. File permissions alone cannot prove its origin. Disable shell tracing, runner diagnostics and driver debug output.

## Local BigQuery

Choose an authorized Google Cloud test project with BigQuery Job User access. No dataset or table grant is required. The driver uses application default credentials (ADC) with the Google HTTPS endpoint, no query cache, no large results, no session and a 10 MiB cap per query. The cap does not replace billing controls.

Set the following in the calling process using the test account's secure configuration store.

| Name | Value |
| --- | --- |
| `APPROOK_IT_BIGQUERY_PROJECT` | Test project ID, 6–30 lowercase letters, digits or hyphens, starting with a letter and ending with a letter or digit |
| `APPROOK_IT_BIGQUERY_LOCATION` | `EU` or `US` |
| `GOOGLE_APPLICATION_CREDENTIALS` | Absolute path to a verified local ADC file |

Use an existing [Google credential configuration](https://cloud.google.com/docs/authentication/application-default-credentials) of type `authorized_user` or `service_account`. Verify the account, key source and any URLs. The local runner rejects arbitrary credential sources, custom endpoints, other universes, executable commands, duplicate fields and implicit account selection. If present, the token URI must be exactly `https://oauth2.googleapis.com/token`. Do not provision a new long-lived key for this check.

```powershell
pwsh -NoProfile -File providers/scripts/test-cloud-providers.ps1 -Provider bigquery -Java 21 -ExpectedSha $verifiedCommit
```

## Local Snowflake

Use the [dedicated account procedure](../provider-snowflake/live-verification.md). Limit the role to USAGE on the auto-suspending X-Small warehouse, database and schema. Set `APPROOK_IT_SNOWFLAKE_CONFIG` to the absolute path of a protected JSON file and `SNOWFLAKE_TEST_HOST` independently to the approved account DNS name. Check both before running.

Use the [configuration shape](../provider-snowflake/examples/snowflake.json) with the actual account host, uppercase unquoted identifiers and an encrypted PKCS#8 RSA key of at least 2048 bits. Use a separate private key file outside the checkout. Set `private_key_pwd` in the protected file through the secret manager. Keep `authenticator` at `SNOWFLAKE_JWT`, `ssl` true and `ocspFailOpen` false. The optional integer `loginTimeout` accepts 1–30 seconds. Only the host, optional port 443 and optional trailing slash belong in the URL. Unknown or duplicate fields, proxies, redirects, alternate endpoints and TLS exceptions fail before the connection.

The runner writes one private configuration and a key copy. It sets `JDBC_QUERY_RESULT_FORMAT` to `JSON` if absent. Any other value fails. The original files stay unchanged. A 30-second deadline covers DNS, TCP and TLS. The same PowerShell process checks the hostname, SNI and certificate chain using system trust. JDBC then applies its own TLS and OCSP checks.

```powershell
pwsh -NoProfile -File providers/scripts/test-cloud-providers.ps1 -Provider snowflake -Java 21 -ExpectedSha $verifiedCommit
```

## Protected manual runs

The environment owner prepares the following two GitHub environments separately. Configure required reviewers, prevent self-approval, disable administrator bypass and allow only the exact branch `main` through a custom deployment branch policy. Do not allow tags. Cancel and confirm termination of pending and running live jobs before changing an environment or policy. Start a new dispatch afterward. A policy can change between preflight and execution.

Before first use, verify anonymous GET access with API version `2026-03-10` and media type `application/vnd.github+json` for each [environment](https://docs.github.com/en/rest/deployments/environments#get-an-environment) and its [deployment branch policies](https://docs.github.com/en/rest/deployments/branch-policies#list-deployment-branch-policies). Require a user or team reviewer, `prevent_self_review=true`, and exactly one policy with `type=branch` and `name=main`. Missing type, additional pages or unavailable responses block access. Keep only the status and pass or fail outcome.

Store each entry as a separate environment secret. Keep these names out of repository and organization secrets to avoid fallback.

| Environment | Secrets |
| --- | --- |
| `bigquery-live` | `GCP_PROJECT_ID`, `BIGQUERY_LOCATION`, `GCP_WORKLOAD_IDENTITY_PROVIDER`, `GCP_SERVICE_ACCOUNT` |
| `snowflake-live` | `SNOWFLAKE_TEST_HOST`, `SNOWFLAKE_IT_USER`, `SNOWFLAKE_IT_ROLE`, `SNOWFLAKE_IT_WAREHOUSE`, `SNOWFLAKE_IT_DB`, `SNOWFLAKE_IT_SCHEMA`, `SNOWFLAKE_IT_KEY_P8`, `SNOWFLAKE_IT_KEY_PASSPHRASE` |

For BigQuery use [Workload Identity Federation](https://cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines) with a dedicated service account in the selected project. Specify the full provider resource starting with `projects/<numeric-project-number>/locations/global/`. Limit the trust condition to the numeric owner and repository IDs, manual event, main branch, exact workflow path and environment. Grant BigQuery Job User only to that service account. Use short-lived federation without a stored Google key.

**The entire BigQuery job has OIDC permission.** Verify all steps, action entry points and post steps, the JDK, Maven, plugins, drivers and test code for the selected SHA before granting access. Environment filtering in child processes cannot isolate malicious code on the same host. Snowflake receives no OIDC permission. Supply the encrypted PEM and its passphrase separately. Both entry points enforce JSON results for Snowflake.

In Actions, select **Live cloud JDBC checks**, choose `main`, one provider and the complete verified commit as `expected_sha`. Use a new dispatch for every attempt. The jobs reject reruns, including a rerun of the result job alone. No automatic PR, schedule or cluster trigger has account access.

## Evidence and cleanup

The Java 21 report must contain exactly two successful test cases with a separate closing line for each prefill mode. The selected job must emit a fresh `result_21` for the same run, first attempt, provider and SHA. The other provider must be skipped. Record only provider, commit, Java and driver versions, modes, counts and sanitized status. Keep raw output, dumps, credentials and service identifiers out of logs and attachments.

Live Maven has a ten-minute deadline. The runner checks descendants before reading the report or removing private files. If termination or cleanup cannot be confirmed, keep the checkout isolated. Have its owner verify that all processes have stopped before disposing of the checkout and private files. A forced termination can interrupt cleanup. Always discard the hosted runner. Revoke any temporary access through the account owner.

## Offline checks

Use JDK 21, Node.js 24, Git and PowerShell 7.5 or newer. Use a trusted local copy of `google-github-actions/auth` at `7c6bc770dae815cd3e89ee6cdf493a5fab2cc093` with `action.yml`, `dist/main/index.js` and `dist/post/index.js` from that revision. The suite checks their hashes and uses synthetic accounts, local TLS and a simulated token exchange. Run without real credentials. Repeat the checks before changing the action revision.

```powershell
pwsh -NoProfile -File providers/scripts/test-cloud-providers-checks.ps1 -AuthDirectory $verifiedActionDirectory
mvn -B -ntp -pl providers/provider,providers/provider-integration-tests -am "-Dtest=CloudPoolCloseTest,BigQueryProviderTest,SnowflakeProviderTest,OptionalDataSourcePackageTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```
