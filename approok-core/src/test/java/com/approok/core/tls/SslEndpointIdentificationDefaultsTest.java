package com.approok.core.tls;

import static org.junit.jupiter.api.Assertions.*;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;

import org.junit.jupiter.api.Test;

/**
 * Documents the JDK default for endpoint identification on SSLEngine.
 *
 * If defaults ever change (e.g., JDK enabling HTTPS identification implicitly),
 * this test will catch it.
 */
public class SslEndpointIdentificationDefaultsTest {

	@Test
	public void endpointIdentificationAlgorithmDefault_isNullOrEmpty() throws Exception {
		SSLContext ctx = SSLContext.getInstance("TLS");
		ctx.init(null, null, null);

		SSLEngine engine = ctx.createSSLEngine("example.com", 443);
		SSLParameters params = engine.getSSLParameters();
		String algo = params.getEndpointIdentificationAlgorithm();

		// JDK default is typically null (hostname verification OFF unless explicitly enabled)
		assertTrue(algo == null || algo.isEmpty(), "Expected default endpointIdentificationAlgorithm to be null/empty but was: " + algo);
	}
}
