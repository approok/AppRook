package com.approok.core.tls;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.socket.tcp.NetworkClientConfig;

import io.netty.handler.ssl.SslProvider;

class PfxConfigCopyTest {

	@Test
	void copyRetainsPkcs12TypeAndSettings(@TempDir Path directory) throws IOException {
		// Only the configuration is copied. The input contains no certificate or private key.
		byte[] contents = { 1, 2, 3 };
		Path file = Files.write(directory.resolve("synthetic.p12"), contents);
		String password = UUID.randomUUID().toString();
		var source = new PfxConfig().setKeySotoreFile(file).setPassword(password).setProvider(SslProvider.OPENSSL);

		KeyStoreConfig copy = source.copy();

		assertNotSame(source, copy);
		assertInstanceOf(PfxConfig.class, copy);
		assertEquals("PKCS12", copy.getType());
		assertEquals(file, copy.getKeyStoreFile().toPath());
		assertArrayEquals(contents, copy.getBuffer().getBytes());
		assertEquals(SslProvider.OPENSSL, copy.getProvider());
		assertTrue(Arrays.equals(password.toCharArray(), copy.getPassword()));
	}

	@Test
	void clientCopyPreservesPkcs12KeysAndJksTrust() {
		checkClientCopy(new PfxConfig(), new JksConfig());
	}

	@Test
	void clientCopyPreservesJksKeysAndPkcs12Trust() {
		checkClientCopy(new JksConfig(), new PfxConfig());
	}

	private static void checkClientCopy(KeyStoreConfig keys, KeyStoreConfig trust) {
		var client = new NetworkClientConfig();
		client.setKeyStoreConfig(keys.setPassword(UUID.randomUUID().toString()));
		client.setTrustStoreConfig(trust.setPassword(UUID.randomUUID().toString()));

		var copy = new NetworkClientConfig(client);

		checkStore(keys, copy.getKeyStoreConfig());
		checkStore(trust, copy.getTrustStoreConfig());
	}

	private static void checkStore(KeyStoreConfig source, KeyStoreConfig copy) {
		assertNotSame(source, copy);
		assertEquals(source.getClass(), copy.getClass());
		assertEquals(source.getType(), copy.getType());
		assertTrue(Arrays.equals(source.getPassword(), copy.getPassword()));
	}
}
