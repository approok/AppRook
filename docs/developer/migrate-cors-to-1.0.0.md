# Migrate CORS to AppRook 1.0.0

AppRook 1.0.0 enables CORS only for explicitly named HTTP(S) origins. The default is off. An enabled wildcard or malformed origin fails before the listener binds. Credentials require an explicit opt-in and opaque origins receive no permission.

1. Inventory the browser applications that use each endpoint. Record their complete origins and whether they send credentials.
2. Configure the browser-facing listener. Use the Gateway configuration for traffic that goes through Gateway and REST configuration for direct browser access. In a Gateway deployment, leave the backend CORS policy off. Preserve any application checks that use the Origin request header.
3. Replace `"origins": "*"` with a named origin or an array of named origins. Remove legacy `allowAdditionalNullOrigin: true`. For a client that needs credentials, select `allowCredentials: true` and list the exact methods and headers. Leave CORS disabled for services that serve no cross-origin browser clients.
4. Restart the listener and check a real browser’s preflight and normal request. Verify the allowed origin, credentials where applicable, one allow-origin response header and no permission for an unlisted origin. Repeat the check for both direct and Gateway paths used by your deployment.

Restore a previously verified restricted policy or turn CORS off while resolving a configuration problem. If restoring an older AppRook binary, restore its verified secure configuration with it. Older versions expect one origin string and use different defaults for credentials and opaque origins. Keep those capability settings explicit in the rollback configuration.

See [Cross-origin access](configs/network.md#cross-origin-access) for JSON and Java configuration.
