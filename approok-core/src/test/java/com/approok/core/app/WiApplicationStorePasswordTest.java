package com.approok.core.app;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.SslConfig;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.type.DiscoveryType;

/** Checks the existing store option mapping without deployment, private keys or TLS connections. */
class WiApplicationStorePasswordTest {
    @TempDir Path directory;

    @Test void jksIndependentInputs() throws Exception { check("JKS", false); }
    @Test void pkcs12IndependentInputs() throws Exception { check("PKCS12", false); }
    @Test void jksEqualInputsControl() throws Exception { check("JKS", true); }
    @Test void pkcs12EqualInputsControl() throws Exception { check("PKCS12", true); }

    private Path emptyStore(String name, String type, String value) throws Exception {
        Path file = directory.resolve(name);
        KeyStore store = KeyStore.getInstance(type);
        store.load(null, null);
        char[] password = value.toCharArray();
        try (var output = Files.newOutputStream(file)) {
            store.store(output, password);
        } finally {
            Arrays.fill(password, '\0');
        }
        return file;
    }

    private static boolean matches(KeyStoreConfig config, String input) {
        char[] actual = config.getPassword();
        char[] expected = input.toCharArray();
        try {
            return Arrays.equals(actual, expected);
        } finally {
            Arrays.fill(actual, '\0');
            Arrays.fill(expected, '\0');
        }
    }

    private void check(String type, boolean shared) throws Exception {
        String keyInput = UUID.randomUUID().toString();
        String trustInput = shared ? keyInput : UUID.randomUUID().toString();
        assertEquals(shared, keyInput.equals(trustInput));
        Path keys = emptyStore("node", type, keyInput);
        Path trust = emptyStore("trust", type, trustInput);
        var ssl = SslConfig.create(keys, keyInput, type, trust, trustInput, type).setSsl(true);
        assertTrue(keyInput.equals(ssl.getKeyStorePassword()), "Key input was not retained");
        assertTrue(trustInput.equals(ssl.getTrustStorePassword()), "Trust input was not retained");

        var runtime = AppRookConfig.defaultConfig();
        runtime.setSecurityProfile(SecurityProfile.PRODUCTION);
        runtime.setWorkerThreadCount(1);
        runtime.setContextThreadCount(1);
        var app = new WiApplication("store-mapping", runtime) {
            @Override public void initAttributes(Map<String, Object> attributes) {}
        };
        try {
            var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
            var node = new CommunicationSpiConfig();
            app.setClusterConfig(new ClusterConfig("mapping").setSslConfiguration(ssl)
                    .setDiscoverySpiConfig(discovery).setCommunicationSpiConfig(node));
            var init = WiApplication.class.getDeclaredMethod("initializeSslConfig", SslConfig.class, Handler.class);
            init.setAccessible(true);
            Handler<Object> failed = result -> fail("Store option initialization was rejected");
            assertFalse((boolean) init.invoke(app, ssl, failed));
            var settings = List.of(discovery.getClientConfig(), discovery.getServerConfig(),
                    node.getClientConfig(), node.getServerConfig());
            int correctKeys = 0, correctTrust = 0, trustAsKey = 0;
            for (var transport : settings) {
                var keyOptions = transport.getKeyStoreConfig();
                var trustOptions = transport.getTrustStoreConfig();
                assertEquals(keys, keyOptions.getKeyStoreFile().toPath());
                assertEquals(trust, trustOptions.getKeyStoreFile().toPath());
                assertEquals(type, keyOptions.getType());
                assertEquals(type, trustOptions.getType());
                if (matches(keyOptions, keyInput)) correctKeys++;
                if (matches(trustOptions, trustInput)) correctTrust++;
                if (!shared && matches(keyOptions, trustInput)) trustAsKey++;
            }
            assertEquals(0, trustAsKey, "The trust store password must not replace a different key store password");
            int keyCount = correctKeys, trustCount = correctTrust;
            assertAll(() -> assertEquals(4, keyCount, "Key-store password must come from its own field"),
                    () -> assertEquals(4, trustCount, "Trust-store password must come from its own field"));
        } finally {
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
}
