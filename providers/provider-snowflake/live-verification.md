# Verify Snowflake against a test account

At [PR #137 revision 94aef6f](https://github.com/approok/AppRook/commit/94aef6f18594270eb80c1d4213125c44c6748a60), two live tests against a dedicated Snowflake test account passed. TLS 1.3 certificate-chain and hostname verification, RSA key-pair authentication and read-only parameterized queries succeeded in both lazy and prefilled pools. The test resources were removed afterward.

To repeat the verification, run the procedure below against an approved Snowflake test account. The default loopback tests and live PostgreSQL/MySQL jobs provide separate evidence.

For the [shared Java 21 runner](../docs/cloud-integration-tests.md#local-snowflake), supply `APPROOK_IT_SNOWFLAKE_CONFIG` and an independent `SNOWFLAKE_TEST_HOST`. It checks TLS in process and requires `JDBC_QUERY_RESULT_FORMAT` to be `JSON` in the private copy. It adds that setting if absent and rejects conflicting values before making a connection. The [protected manual job](../docs/cloud-integration-tests.md#protected-manual-runs) builds the same private configuration from individual environment secrets.

The direct Maven procedure below remains available with its existing input format and separate OpenSSL preflight. Use a disposable checkout and private report directories. Both paths check the session, each query's connection return and the last physical JDBC close.

## Provision a test identity

Ask the account owner for the public account endpoint and a dedicated service user, role, small warehouse, database and schema. Use the same uppercase unquoted user and login name. Give the runtime role only `USAGE` on those three objects. The query uses literal values, so it needs no table privileges. Use an auto-suspending X-Small test warehouse and follow the account's limits on compute and network access.

Have an authorized Snowflake administrator provision or select the test objects. These example grants assume those objects and the test user already exist. Substitute the names from the approved environment.

```sql
GRANT USAGE ON WAREHOUSE APPROOK_IT_WH TO ROLE APPROOK_SNOWFLAKE_IT_ROLE;
GRANT USAGE ON DATABASE APPROOK_IT_DB TO ROLE APPROOK_SNOWFLAKE_IT_ROLE;
GRANT USAGE ON SCHEMA APPROOK_IT_DB.SMOKE TO ROLE APPROOK_SNOWFLAKE_IT_ROLE;
GRANT ROLE APPROOK_SNOWFLAKE_IT_ROLE TO USER APPROOK_SNOWFLAKE_IT;
```

Use a `TYPE = SERVICE` user with an RSA key pair of at least 2048 bits. Generate or obtain a dedicated encrypted PKCS#8 private key through the approved secret-management process. The administrator installs only the public key on the test user. The runtime configuration selects the `SNOWFLAKE_JWT` authenticator. [Snowflake key-pair setup](https://docs.snowflake.com/en/user-guide/key-pair-auth) · [Service users](https://docs.snowflake.com/en/sql-reference/sql/create-user) · [Object grants](https://docs.snowflake.com/en/sql-reference/sql/grant-privilege)

## Configure local and CI secrets

Copy the [example JSON](examples/snowflake.json) to a restricted location outside the checkout. Fill in the authorized host, user, role, warehouse, database and schema. Use the absolute path of the mounted PKCS#8 file for `private_key_file`. Have the secret manager write the passphrase as `private_key_pwd` into the protected JSON at runtime. Supply only the absolute path of the JSON in `APPROOK_IT_SNOWFLAKE_CONFIG`. Restrict both files to the test identity with file mode `0600` or the equivalent ACL. [JDBC connection properties](https://docs.snowflake.com/en/developer-guide/jdbc/jdbc-parameters)

For CI, use a manually approved job on a trusted revision with access to a protected environment. Mount or materialize the two files in a job-private temporary directory and expose the path in that job only. Keep secret access disabled for fork jobs. Leave shell tracing, driver debug logs and JSSE debug logs off. Keep the JSON, key, Maven command diagnostics and raw Surefire reports out of published artifacts.

## Verify the server certificate

Use the actual account host from Snowflake on port 443. Keep parameters out of the JDBC URL. Set `SNOWFLAKE_TEST_HOST` to the same host used in the private JSON. The OpenSSL preflight below uses the runner's trusted CA store, sends the expected server name and stops the test if certificate chain or hostname verification fails.

Use a JDK with a trusted CA store for the JDBC run. Keep `"ssl": true` and `"ocspFailOpen": false` in the JSON. Snowflake JDBC 4.4.1 uses that explicit OCSP setting to require revocation validation. Leave `insecureMode` and `disableOCSPChecks` unset and allow the runner to reach the endpoint and required OCSP services. Resolve trust or routing failures before proceeding. [Snowflake JDBC 4.x release notes](https://docs.snowflake.com/en/release-notes/clients-drivers/jdbc-2026) · [Client connectivity](https://docs.snowflake.com/en/user-guide/client-connectivity-troubleshooting/overview)

## Run the read-only test

From a job-private AppRook checkout on Java 21 or 25, set `APPROOK_IT_SNOWFLAKE_CONFIG` to the protected file path. Run this Bash block locally or in the protected CI job with OpenSSL, Maven and Python 3 on PATH. It verifies the certificate first, then selects the Snowflake test in the same runner. Standard output and standard error from both commands go to private files. The shared job log receives only fixed status messages and test counts from the current run.

```bash
set +x
umask 077
if ! logs=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/approok-snowflake.XXXXXX" 2>/dev/null); then
  printf 'Snowflake private log setup failed.\n'
  exit 1
fi

if openssl s_client -connect "${SNOWFLAKE_TEST_HOST}:443" -servername "$SNOWFLAKE_TEST_HOST" \
    -verify_hostname "$SNOWFLAKE_TEST_HOST" -verify_return_error -brief \
    </dev/null >"$logs/tls.log" 2>&1; then
  printf 'Snowflake TLS preflight passed.\n'
else
  result=$?
  printf 'Snowflake TLS preflight failed.\n'
  exit "$result"
fi

if mvn -B -ntp -pl providers/provider -am "-Dtest=SnowflakeProviderIT" \
    "-Dsurefire.failIfNoSpecifiedTests=false" clean test >"$logs/maven.log" 2>&1; then
  printf 'Snowflake JDBC smoke completed.\n'
else
  result=$?
  printf 'Snowflake JDBC smoke failed.\n'
  exit "$result"
fi

report_status=0
report=providers/provider/target/surefire-reports/TEST-com.approok.provider.SnowflakeProviderIT.xml
python3 - "$report" 2>>"$logs/maven.log" <<'PY' || report_status=$?
import sys
from xml.etree.ElementTree import ParseError, parse

try:
    suite = parse(sys.argv[1]).getroot()
    counts = tuple(int(suite.attrib[name]) for name in ("tests", "failures", "errors", "skipped"))
except (OSError, ParseError, KeyError, ValueError):
    print("Snowflake smoke report unavailable.")
    raise SystemExit(1)
print("Snowflake smoke tests=%d failures=%d errors=%d skipped=%d" % counts)
raise SystemExit(0 if counts == (2, 0, 0, 0) else 1)
PY
if [ "$report_status" -ne 0 ]; then
  printf 'Snowflake smoke result could not be verified.\n'
  exit "$report_status"
fi
printf 'Snowflake JDBC smoke passed.\n'
```

The test opens independent builder sessions through the lazy and prefilled pool paths. It checks the authenticated user and the effective role, warehouse, database and schema. It binds `2` to the predicate in a read-only `SELECT` over literal rows. The ordered pages each have one row and return IDs `2` and `3` in that order. Both paths return their lease to the pool and close it.

## Record evidence and clean up

Keep the reviewed Git SHA, JDK and JDBC driver versions, run timestamp, TLS preflight pass or fail and the Surefire counts for `SnowflakeProviderIT`. A successful live run reports two tests, zero failures, errors and skips. Record the fixed status lines and counts. The temporary `approok-snowflake.*` directory and the Surefire reports are for restricted troubleshooting. When a step fails, share only the sanitized stage and error category.

After the run, remove the job-private config and key files, the temporary log directory and the raw Surefire reports. Have the account owner revoke the test key or remove the test identity if it was provisioned for this run. Delete or suspend only temporary Snowflake resources created for the approved test. The SQL test itself creates no database objects.
