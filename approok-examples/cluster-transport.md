# Start two EventBus members with TCP Discovery

Build the examples and set `$exampleCp` in each PowerShell session as shown in [Run from the command line](README.md#run-from-the-command-line). Run the commands from the repository root. The existing `examples.EventBusByConfigApp` launcher reads a complete application file with `-c --f`. Each invocation stays open. If `APPROOK_SECURITY_PROFILE` is set, it must agree with the profile in the file.

## Local Development

[development.json](src/main/resources/examples/cluster/development.json) starts the first member on `127.0.0.1` with an empty seed list. It uses plaintext. Keep both listeners and all seeds on loopback.

```powershell
java -cp $exampleCp examples.EventBusByConfigApp -c --f approok-examples/src/main/resources/examples/cluster/development.json
```

For a second JVM on the same host, save a separate working copy as `local-member.json`. Keep the cluster name and ID. Change these four values in the copy.

| Field | Value |
| --- | --- |
| `name` | `"local-member"` |
| `clusterConfig.communicationSpiConfig.localAddress.port` | `4382` |
| `clusterConfig.discoverySpiConfig.localAddress.port` | `45301` |
| `clusterConfig.discoverySpiConfig.ips` | `["127.0.0.1:45300"]` |

In the second terminal, run `java -cp $exampleCp examples.EventBusByConfigApp -c --f local-member.json`. Choose other free listener ports if needed. The seed address always uses the first member's Discovery port.

## Production with mutual TLS

[production.json](src/main/resources/examples/cluster/production.json) joins an existing seed. It binds Node TCP on port 4381 and TCP Discovery on port 45300. Both channels require a client certificate, verify the peer and check the endpoint. For this template, run each member on its own IP address. Supply the following environment variables per process before launch.

| Input | Meaning |
| --- | --- |
| `APPROOK_CLUSTER_ID` | Shared canonical lowercase cluster UUID, matching the certificate URI. Keep the same cluster name on every member. |
| `APPROOK_MEMBER_NAME` | A distinct display name for this member. Its authenticated identity comes from the certificate. |
| `APPROOK_MEMBER_IP` | A local IPv4 address reachable by the other members and present as an IP SAN in the certificate. |
| `APPROOK_DISCOVERY_SEED` | The first member's concrete IPv4 address and Discovery port in `IPv4:45300` form. |
| `APPROOK_NODE_STORE_PATH` and `APPROOK_NODE_STORE_PASSWORD` | Absolute path to this member's PKCS12 private key and certificate chain, and its own store password. |
| `APPROOK_TRUST_STORE_PATH` and `APPROOK_TRUST_STORE_PASSWORD` | Absolute path to the separate PKCS12 store that trusts the intended cluster peers, and its own password. |

Use a different key per member. Each leaf certificate needs client and server authentication usage, the matching IP SAN and exactly one AppRook member URI SAN of the form `urn:approok:cluster:<cluster-uuid>:member:<member-uuid>`. Use canonical lowercase UUIDs. Both channels use the same local identity. Keep key material and passwords outside the JSON and source tree.

For a new cluster, start the first member from a separate copy with `clusterConfig.discoverySpiConfig.ips` set to `[]`. Keep all TLS settings. Run the command below with that copy's path first. Once the seed starts, use the unmodified template on the joining member.

```powershell
java -cp $exampleCp examples.EventBusByConfigApp -c --f approok-examples/src/main/resources/examples/cluster/production.json
```

## Check the result

Look for `Event bus example started.` in each terminal. Confirm the seed reports `NODE_JOINED` with `online=2`. Stop the joining process first and wait for `NODE_LEFT` with `online=1` before stopping the seed. These examples exercise membership. They add no EventBus access entries and register no extra Java message classes.

## Frame and memory limits

Both channels set `maxInboundFrameBytes` in bytes. Each runtime shares one `appRookConfig.tcpMemory` budget across its inbound TCP channels. These example sizes are deliberately below the defaults. Size a deployment for its own message sizes and concurrency.

| Profile | Node frame | Discovery frame | Total | Reserved for Discovery | Maximum ordinary data |
| --- | ---: | ---: | ---: | ---: | ---: |
| Development | 2 MiB | 64 KiB | 16 MiB | 2 MiB | 14 MiB |
| Production | 4 MiB | 128 KiB | 32 MiB | 4 MiB | 28 MiB |

`SIMPLE` enforces the hard limits. The Production example uses `ADAPTIVE` with an 8 MiB per-connection soft threshold, a 75% pressure threshold and a 92% critical heap threshold. The reserve is part of the total. See [network settings](../docs/developer/configs/network.md) for the other transport options.
