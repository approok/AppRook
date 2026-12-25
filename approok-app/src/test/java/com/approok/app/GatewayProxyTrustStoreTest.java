package com.approok.app;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;

import examples.GatewayByConfigApp;

class GatewayProxyTrustStoreTest {
    @TempDir static Path dir;
    private static final String PASSWORD = UUID.randomUUID().toString();
    private static final String SERVER_PASSWORD = UUID.randomUUID().toString();
    private static Certificate certificate;

    @BeforeAll
    static void createLocalStores() throws Exception {
        String exe = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", exe);
        Path server = dir.resolve("server.p12");
        var builder = new ProcessBuilder(keytool.toString(), "-genkeypair", "-keyalg", "RSA", "-keysize", "2048",
                "-alias", "origin", "-dname", "CN=localhost", "-validity", "1", "-storetype", "PKCS12",
                "-keystore", server.toString(), "-storepass:env", "LOCAL_TEST_STORE", "-noprompt")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().put("LOCAL_TEST_STORE", SERVER_PASSWORD);
        var process = builder.start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
        certificate = KeyStore.getInstance(server.toFile(), SERVER_PASSWORD.toCharArray()).getCertificate("origin");
        for (String type : new String[]{"PKCS12", "JKS"}) {
            var trust = KeyStore.getInstance(type);
            trust.load(null, null);
            trust.setCertificateEntry("origin", certificate);
            try (var output = Files.newOutputStream(dir.resolve(type))) {
                trust.store(output, PASSWORD.toCharArray());
            }
        }
    }

    private static JsonObject store(String type) {
        KeyStoreConfig config = "PKCS12".equals(type) ? new PfxConfig() : new JksConfig();
        config.setKeySotoreFile(dir.resolve(type)).setPassword(PASSWORD);
        return new JsonObject(Json.encode(config));
    }

    private static JsonObject proxy(Object store) {
        return new JsonObject().put("ssl", true).put("hostnameVerification", true)
                .put("hostnameVerificationAlgorithm", "HTTPS").put("trustAll", false)
                .put("connectTimeout", 2345).put("trustStoreConfig", store);
    }

    private static HttpClientConfig decode(JsonObject client) {
        var gateway = new JsonObject().put("proxyClientConfig", client);
        return Json.decodeValue(gateway.encode(), GatewayConfig.class).getProxyClientConfig();
    }

    private static void roundTrip(String type, Class<?> expected) throws Exception {
        var client = decode(proxy(store(type)));
        var actual = client.getTrustStoreConfig();
        assertInstanceOf(expected, actual);
        assertEquals(dir.resolve(type), actual.getKeyStoreFile().toPath());
        assertEquals(type, actual.getType());
        assertEquals(2345, client.getConnectTimeout());
        assertTrue(client.isSsl() && client.isHostnameVerification() && !client.isTrustAll());
        KeyStore restored = KeyStore.getInstance(type);
        try (var input = new java.io.ByteArrayInputStream(actual.getBuffer().getBytes())) {
            restored.load(input, actual.getPassword());
        }
        assertEquals(certificate, restored.getCertificate("origin"));
    }

    @Test void pkcs12RoundTrip() throws Exception { roundTrip("PKCS12", PfxConfig.class); }
    @Test void jksRoundTrip() throws Exception { roundTrip("JKS", JksConfig.class); }

    @Test void tlsUsesTheValidatedBytesAfterFileReplacement() throws Exception {
        for (String type : new String[]{"PKCS12", "JKS"}) {
            Path file = Files.copy(dir.resolve(type), dir.resolve("rotated-" + type));
            var client = decode(proxy(store(type).put("keyStoreFile", file.toString())));
            var loaded = client.getTrustStoreConfig();
            var original = Files.readAllBytes(file);
            Files.writeString(file, "replaced after configuration");
            assertArrayEquals(original, loaded.getBuffer().getBytes());
            var managers = loaded.helper().getTrustManagerFactory().getTrustManagers();
            var trust = java.util.Arrays.stream(managers).filter(javax.net.ssl.X509TrustManager.class::isInstance)
                    .map(javax.net.ssl.X509TrustManager.class::cast).findFirst().orElseThrow();
            assertArrayEquals(new Certificate[]{certificate}, trust.getAcceptedIssuers());
        }
    }

    @Test void omittedStoreAndClientKeepDefaults() {
        assertNull(Json.decodeValue("{}", GatewayConfig.class).getProxyClientConfig());
        var client = decode(new JsonObject().put("connectTimeout", 2345));
        assertEquals(2345, client.getConnectTimeout());
        assertNull(client.getTrustStoreConfig());
        assertEquals(new HttpClientConfig().isTrustAll(), client.isTrustAll());
    }

    @Test void onlyGatewayHandlesTheAbstractStore() {
        var json = proxy(store("JKS")).encode();
        assertThrows(JsonDecodeException.class, () -> Json.decodeValue(json, HttpClientConfig.class));
    }

    @Test void formatFileAndOwnPasswordRequired() {
        for (var name : new String[]{"type", "password", "keyStoreFile"}) {
            var value = store("PKCS12");
            value.remove(name);
            assertThrows(JsonDecodeException.class, () -> decode(proxy(value)));
            for (Object invalid : new Object[]{null, false, 42, " ", new JsonObject()}) {
                value.put(name, invalid);
                assertThrows(JsonDecodeException.class, () -> decode(proxy(value)));
            }
        }
    }

    @Test void rejectsWrongFormatAndMissingFile() {
        for (String type : new String[]{"JKS", "PFX", "unknown"}) {
            assertThrows(JsonDecodeException.class, () -> decode(proxy(store("PKCS12").put("type", type))));
        }
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS").put("type", "PKCS12"))));
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS").put("keyStoreFile", dir.resolve("absent").toString()))));
    }

    @Test void rejectsListenerPasswordAndKeyMaterial() {
        var invalid = store("JKS").put("password", SERVER_PASSWORD);
        var failure = assertThrows(JsonDecodeException.class, () -> decode(proxy(invalid)));
        assertFalse(failure.getMessage().contains(SERVER_PASSWORD));
        var server = store("PKCS12").put("keyStoreFile", dir.resolve("server.p12").toString())
                .put("password", SERVER_PASSWORD);
        assertThrows(JsonDecodeException.class, () -> decode(proxy(server)));
    }

    @Test void rejectsAmbiguityAndInvalidStoreValues() {
        for (Object value : new Object[]{null, "JKS", true, new JsonObject()}) {
            assertThrows(JsonDecodeException.class, () -> decode(proxy(value)));
        }
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS").put("provider", "other"))));
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS").put("keySotoreFile", "other"))));
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS")).put("trustAll", true)));
    }

    @Test void duplicateFieldsInGatewayFileCannotBeCollapsedBeforeBinding() throws Exception {
        String valid = new JsonObject().put("type", "GatewayApp").put("gatewayConfig",
                new JsonObject().put("proxyClientConfig", proxy(store("JKS")))).encode();
        String duplicate = valid.replace("\"type\":\"JKS\"", "\"type\":\"PKCS12\",\"type\":\"JKS\"");
        assertNotEquals(valid, duplicate);
        assertNotNull(loadFile(valid));
        assertNull(loadFile(duplicate));
        assertNull(loadFile(valid.replace("\"password\":", "\"password\":\"ignored\",\"password\":")));
        assertNull(loadFile(valid.replace("\"trustStoreConfig\":", "\"trustStoreConfig\":{},\"trustStoreConfig\":")));
        assertNull(loadFile(valid.replace("\"proxyClientConfig\":", "\"proxyClientConfig\":{},\"proxyClientConfig\":")));
        assertNull(loadFile(valid.replace("\"gatewayConfig\":", "\"gatewayConfig\":{},\"gatewayConfig\":")));
    }

    @Test void duplicateHandlingIsLocalToGatewayTrust() throws Exception {
        var settings = "{\"trustStoreConfig\":{\"type\":\"JKS\",\"type\":\"PKCS12\"}}";
        var gateway = "{\"proxyClientConfig\":" + settings + "}";
        assertThrows(JsonDecodeException.class, () -> Json.decodeValue(gateway, GatewayConfig.class));
        assertNotNull(loadFile("{\"type\":\"RestAPIApp\",\"gatewayConfig\":" + gateway + "}"));
        assertNotNull(loadFile("{\"type\":\"GatewayApp\",\"application\":{\"type\":1,\"type\":2}}"));
        var other = "{\"proxyClientConfig\":{\"connectTimeout\":1000,\"connectTimeout\":2000}}";
        assertEquals(2000, Json.decodeValue(other, GatewayConfig.class).getProxyClientConfig().getConnectTimeout());
    }

    @Test void unreadableStoreContentsAndEmptyStoresAreRejected() throws Exception {
        Path bogus = Files.writeString(dir.resolve("invalid"), "not a store");
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("JKS").put("keyStoreFile", bogus.toString()))));
        Path empty = dir.resolve("empty.p12");
        var noAnchors = KeyStore.getInstance("PKCS12");
        noAnchors.load(null, null);
        try (var stream = Files.newOutputStream(empty)) {
            noAnchors.store(stream, PASSWORD.toCharArray());
        }
        assertThrows(JsonDecodeException.class, () -> decode(proxy(store("PKCS12").put("keyStoreFile", empty.toString()))));
    }

    private static JsonObject loadFile(String json) throws Exception {
        var file = Files.createTempFile(dir, "gateway-", ".json");
        Files.writeString(file, json);
        var wrapper = new GatewayByConfigApp() {
            @Override public void beforeBuild(JsonObject settings) { }
        };
        new ApplicationInitializer(new String[]{"-c", "--f", file.toString()}, wrapper).init();
        return wrapper.getConfig();
    }
}
