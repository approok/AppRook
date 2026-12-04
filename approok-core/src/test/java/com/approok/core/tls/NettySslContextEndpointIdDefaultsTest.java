package com.approok.core.tls;

import static org.junit.jupiter.api.Assertions.*;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;

import org.junit.jupiter.api.Test;

import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;

/**
 * Checks what endpointIdentificationAlgorithm is set to on an SSLEngine created via Netty SslContext.
 *
 * This helps diagnose cases where Netty or JDK defaults change and enable hostname verification implicitly.
 */
public class NettySslContextEndpointIdDefaultsTest {

	@Test
	public void nettyNewEngine_defaultEndpointIdentification_isHttpsOnJdk25_andNotClearedViaSslParameters() throws Exception {
		SslContext ctx = SslContextBuilder.forClient()
				.trustManager(InsecureTrustManagerFactory.INSTANCE)
				.build();

		SSLEngine engine = ctx.newEngine(io.netty.buffer.UnpooledByteBufAllocator.DEFAULT, "example.com", 443);
		SSLParameters p = engine.getSSLParameters();
		String algo = p.getEndpointIdentificationAlgorithm();
		assertEquals("HTTPS", algo,
				"Expected Netty newEngine default endpointIdentificationAlgorithm to be HTTPS on this runtime");

		// Attempt to force off via SSLParameters (may not affect engine behavior on this runtime)
		p.setEndpointIdentificationAlgorithm(null);
		engine.setSSLParameters(p);
		String after = engine.getSSLParameters().getEndpointIdentificationAlgorithm();
		assertEquals("HTTPS", after,
				"On this runtime, Netty/JDK keeps endpointIdentificationAlgorithm as HTTPS even after attempting to clear it");
	}
}