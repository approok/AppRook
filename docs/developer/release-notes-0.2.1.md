# AppRook 0.2.1 release notes draft

## Query Snowflake

Declare `com.approok.provider:provider-snowflake:0.2.1` explicitly to query Snowflake using the SQL builder. The adapter brings in Snowflake JDBC as its own dependency. Loopback verification covers builder initialization and parameterized pagination. The adapter also passed read-only tests in lazy and prefilled pools against a Snowflake test account using TLS 1.3 with hostname verification and RSA key-pair authentication. [Setup and example](../../providers/provider-snowflake/README.md) · [Live verification](../../providers/provider-snowflake/live-verification.md)
