# AppRook Kubernetes reference

This reference describes a five-member cluster on a single Kubernetes namespace. It provides a role-neutral runtime image and workload templates. Before deployment, supply the securely configured application launchers, runtime JARs, cluster credentials and application configuration described below. Validate the resulting deployment against the acceptance checks.

| Workload | Replicas | HTTPS service port |
| --- | ---: | ---: |
| Discovery | 1 | 8381 |
| Gateway | 1 | 8443 |
| Auth | 1 | 8444 |
| REST | 2 | 8445 |

The two REST instances are separate one-replica Deployments serving one logical REST service. Each member has its own Secret and identity. Recreate avoids overlapping instances sharing an identity during a defined replacement. Node transport uses port 4381 on each individual Pod. HTTPS services are ClusterIP. The template uses a dedicated namespace and does not expose application health outside a Pod.

## Build a local image

On a Linux machine with Buildah, prepare a local base image containing Java 21 (including jdk.httpserver), POSIX shell, grep and curl. Supply its fixed reference and an assembled directory of application and runtime dependency JARs from the same AppRook build. The configured launcher main classes must accept the arguments -c --f <file>. They must handle termination and return a failure status on startup failure.

From this directory:

```sh
bash build-local-image.sh "$LOCAL_JAVA21_BASE" "$CANDIDATE_TAG" "$RUNTIME_JARS_DIR" "$NEW_IMAGE_ARCHIVE"
```

The script uses the existing local base, disables network access during build, copies only JARs and the runtime scripts, creates localhost/approok/reference:<tag>, then writes a tagged Docker archive and its SHA-256. The output archive path must be new with an existing parent directory. Distribute the archive to the participating nodes through the cluster operator's local image import procedure, and verify that the image is present under the matching tag.

The container runs as UID/GID 10001 and starts Java as PID 1. The mounted application configuration and TLS material are read-only. The working directory is /var/approok. Its emptyDir is ephemeral; supply an explicitly managed store where a service requires data to survive replacement.

## Complete the workload template

[workloads.template.yaml](workloads.template.yaml) uses YAML 1.2 JSON documents. It intentionally depends on the final application settings and distinct TLS identities. Follow [the configuration contract](config-contract.md) and the [startup guide](../../../docs/developer/configs/startup.md).

- Choose a dedicated namespace and replace REPLACE_WITH_CANDIDATE_TAG, REPLACE_OWNER and REPLACE_UTC_EXPIRY with appropriate values. Use the built local image tag on every participating node. The expiry label uses a label-compatible UTC format, for example yyyyMMddTHHmmssZ.
- Supply the ConfigMaps and TLS Secrets referenced by the manifest. Supply any additional role-specific authentication or storage references required by the launchers. No credentials belong in the image or the ConfigMap.
- Verify Production security profile, HTTPS Discovery authentication and mutually authenticated node communication for all five members. The peer address must match its certificate SAN. Provide a supported identity and certificate provisioning method that handles Pod IP changes. The Discovery service DNS and the Gateway upstream names must match their respective certificates.
- The reference assumes a secure HTTP Discovery configuration supported by the chosen AppRook candidate. Confirm that support and the member and peer identity binding before using the template. Select valid HTTPS Auth and REST profiles, a protected route and the matching Gateway upstream route. The common REST Service requires both replicas to be ready.

## Pod health and telemetry

The image includes probe.sh. Each exec probe runs in the application container and calls the loopback health listener. The liveness and startup checks use livez. Readiness uses readyz and gates service endpoints. Only an exact HTTP 200 returns success. The script ignores curl configuration and proxy settings and fails on redirects, other status codes and connection errors. The health port is 9465 and remains bound to 127.0.0.1 inside each Pod.

Use AppRook Management for authenticated telemetry. Configure producers and a Management instance to use the same cluster and collector destination. The health listener has no metrics service. For details see [the operations guide](../../../docs/developer/configs/operations.md).

## Deployment acceptance

Record the application and image identifiers, effective profile and addresses, role configuration and source version. Check all five members, matching Discovery registrations, authenticated peer connections and two distinct ready REST endpoints. Verify localhost probe success and readiness failure when a required local condition disappears, and confirm that app health is inaccessible at the Pod IP or through a Service.

Use synthetic inputs to exercise Gateway, Auth and REST. Verify a permitted request, a rejected request, and correct responses from both REST instances. Confirm authenticated Management can observe synthetic events from two distinct producer identities when telemetry is configured. Check shutdown, endpoint withdrawal, peer removal and fresh authenticated registration following a controlled REST replacement. Verify the process exits within the configured grace period and the second replica remains available.

The reference does not provide high availability for the singleton roles. The proposed resource budgets and timing values require validation in the target environment. Image build, import and deployment acceptance must be repeated against the selected runtime and cluster. The template has no claim of cluster performance.
