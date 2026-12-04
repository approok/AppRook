package com.approok.test.ceph;

import java.io.File;
import java.net.URI;

import com.amazonaws.auth.AWSStaticCredentialsProvider;
import com.amazonaws.auth.BasicAWSCredentials;
import com.amazonaws.client.builder.AwsClientBuilder.EndpointConfiguration;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3Client;

/** Lists buckets on an explicitly selected S3-compatible demo endpoint. */
public class S3Test {

	/** Creates the S3 example. */
	public S3Test() {
	}

	/** Lists buckets and optionally uploads a caller-selected sample file. */
	public static void main(String[] args) {
		if (args.length != 2 && args.length != 4) {
			throw new IllegalArgumentException("Usage: S3Test <endpoint-url> <region> [<bucket> <sample-file>]");
		}
		URI endpoint = URI.create(args[0]);
		if (!("https".equalsIgnoreCase(endpoint.getScheme()) || "http".equalsIgnoreCase(endpoint.getScheme()))
				|| endpoint.getHost() == null || endpoint.getUserInfo() != null) {
			throw new IllegalArgumentException("Provide an HTTP or HTTPS S3 endpoint without credentials");
		}

		String accessKeyId = System.getenv("AWS_ACCESS_KEY_ID");
		String secretKey = System.getenv("AWS_SECRET_ACCESS_KEY");
		if (accessKeyId == null || accessKeyId.isBlank() || secretKey == null || secretKey.isBlank()) {
			throw new IllegalArgumentException("Set AWS_ACCESS_KEY_ID and AWS_SECRET_ACCESS_KEY for the demo account");
		}

		AmazonS3 client = AmazonS3Client.builder()
				.withCredentials(new AWSStaticCredentialsProvider(new BasicAWSCredentials(accessKeyId, secretKey)))
				.withEndpointConfiguration(new EndpointConfiguration(endpoint.toString(), args[1]))
				.withPathStyleAccessEnabled(true)
				.build();
		try {
			System.out.println("Buckets available: " + client.listBuckets().size());
			if (args.length == 4) {
				File sample = new File(args[3]);
				client.putObject(args[2], sample.getName(), sample);
				System.out.println("Sample file uploaded");
			}
		} finally {
			client.shutdown();
		}
	}
}
