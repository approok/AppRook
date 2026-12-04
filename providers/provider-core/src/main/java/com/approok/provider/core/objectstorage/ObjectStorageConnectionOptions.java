package com.approok.provider.core.objectstorage;

import java.net.URI;
import java.util.Objects;

/** Settings for an object storage provider bound to one bucket. */
public final class ObjectStorageConnectionOptions {
    private final String bucket;
    private final String region;
    private final URI endpoint;
    private final String accessKeyId;
    private final String secretAccessKey;

    private ObjectStorageConnectionOptions(String bucket, String region, URI endpoint,
                                           String accessKeyId, String secretAccessKey) {
        this.bucket = required(bucket, "Bucket");
        this.region = required(region, "Region");
        this.endpoint = endpoint;
        this.accessKeyId = accessKeyId;
        this.secretAccessKey = secretAccessKey;
    }

    /**
     * Uses the AWS SDK default credentials chain.
     *
     * @param bucket the destination bucket name
     * @param region the storage service region
     * @return connection options using the AWS default endpoint and credentials chain
     */
    public static ObjectStorageConnectionOptions aws(String bucket, String region) {
        return new ObjectStorageConnectionOptions(bucket, region, null, null, null);
    }

    /**
     * Uses explicit credentials and path-style addressing for an S3-compatible endpoint.
     *
     * @param bucket the destination bucket name
     * @param region the storage service region
     * @param endpoint the destination URI
     * @param accessKeyId the configured access key identifier
     * @param secretAccessKey the configured secret access key
     * @return connection options for the supplied S3-compatible endpoint
     */
    public static ObjectStorageConnectionOptions s3Compatible(String bucket, String region, URI endpoint,
                                                               String accessKeyId, String secretAccessKey) {
        Objects.requireNonNull(endpoint, "S3-compatible endpoint is required");
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null
                || !("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("Use an HTTP or HTTPS endpoint without credentials, a query or a fragment");
        }
        return new ObjectStorageConnectionOptions(bucket, region, endpoint,
                required(accessKeyId, "Access key ID"), required(secretAccessKey, "Secret access key"));
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(label + " is required");
        return value;
    }

    /**
     * {@return the bucket used for every operation on this provider}
     */
    public String bucket() { return bucket; }
    /**
     * {@return the region used to address and sign requests}
     */
    public String region() { return region; }
    /**
     * {@return the custom endpoint URI, or {@code null} to use the AWS default}
     */
    public URI endpoint() { return endpoint; }
    /**
     * {@return the configured access key identifier, or {@code null} for default credentials}
     */
    public String accessKeyId() { return accessKeyId; }
    /**
     * {@return the configured secret access key, or {@code null} for default credentials}
     */
    public String secretAccessKey() { return secretAccessKey; }
}
