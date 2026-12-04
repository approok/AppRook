package com.approok.core.tls;

import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;

public class DumpNettySslContext {
	public static void main(String[] args) throws Exception {
		SslContext ctx = SslContextBuilder.forClient().trustManager(InsecureTrustManagerFactory.INSTANCE).build();
		System.out.println("SslContext class: " + ctx.getClass().getName());
		System.out.println("java.version=" + System.getProperty("java.version"));
		System.out.println("java.vendor=" + System.getProperty("java.vendor"));
		// We don't create an engine here due to classpath length issues in ad-hoc runners on Windows.
	}
}