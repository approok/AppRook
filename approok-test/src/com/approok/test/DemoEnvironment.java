package com.approok.test;

import java.net.URI;
import java.nio.file.Path;

import com.approok.core.tls.JksConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.client.HttpClientRequest;

final class DemoEnvironment {

	private DemoEnvironment() {
	}

	static String require(String name) {
		String value = System.getenv(name);
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException("Set " + name + " before running this example");
		}
		return value;
	}

	static URI httpsEndpoint(String value) {
		URI endpoint = URI.create(value);
		if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
				|| endpoint.getUserInfo() != null || endpoint.getRawFragment() != null) {
			throw new IllegalArgumentException("Provide an HTTPS URL without credentials or a fragment");
		}
		return endpoint;
	}

	static String requestTarget(URI endpoint) {
		String path = endpoint.getRawPath().isEmpty() ? "/" : endpoint.getRawPath();
		return endpoint.getRawQuery() == null ? path : path + "?" + endpoint.getRawQuery();
	}

	static void preserveRawQuery(HttpClientRequest request) {
		// The request already includes the raw query, so skip appending its parsed parameters.
		request.params().clear();
	}

	static HttpClientConfig httpsClientConfig() {
		HttpClientConfig config = new HttpClientConfig();
		config.setSsl(true);
		config.setHostnameVerification(true);
		String trustStore = System.getenv("APPROOK_EXAMPLE_TLS_STORE");
		if (trustStore != null && !trustStore.isBlank()) {
			config.setTrustStoreConfig(new JksConfig().setKeySotoreFile(Path.of(trustStore))
					.setPassword(require("APPROOK_EXAMPLE_TLS_PASSWORD")));
		}
		return config;
	}
}
