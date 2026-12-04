package com.approok.core.tls;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.KeyStore;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class KeyStoreHelperTest {
    @Test void loadsTheKeysAndCertificateForTheRequestedAlias(@TempDir Path dir) throws Exception {
        Path store = dir.resolve("sample.jks");
        String password = "test-only";
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", executable);
        Process generate = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "sample",
                "-keyalg", "EC", "-dname", "CN=localhost", "-storetype", "JKS", "-keystore", store.toString(),
                "-storepass", password, "-keypass", password, "-noprompt")
                .redirectErrorStream(true).start();
        try {
            assertTrue(generate.waitFor(20, SECONDS), "keytool timed out");
            assertEquals(0, generate.exitValue(), () -> generate.inputReader().lines().toList().toString());
        } finally {
            generate.destroyForcibly();
        }

        KeyStore expected = KeyStore.getInstance(store.toFile(), password.toCharArray());
        JksConfig config = new JksConfig().setKeySotoreFile(store).setPassword(password);
        try {
            KeyStoreHelper helper = new KeyStoreHelper(config);
            assertEquals(expected.getCertificate("sample"), helper.getCertificate("SAMPLE"));
            assertEquals(expected.getCertificate("sample").getPublicKey(), helper.getPublicKey("SAMPLE"));
            assertEquals(expected.getKey("sample", password.toCharArray()), helper.getPrivateKey("SAMPLE"));
        } finally {
            config.getBuffer().release();
        }
    }
}
