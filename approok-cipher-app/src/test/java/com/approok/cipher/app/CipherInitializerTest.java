package com.approok.cipher.app;

import com.approok.core.json.JsonObject;
import com.approok.security.CipherOptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CipherInitializerTest {
    private static final String OAEP = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding";

    @Test
    void initializesCipherForAnExplicitLocalKeyPair() throws Exception {
        var initializer = new CipherInitializer();
        initializer.initCipher(CipherOptions.defaultCipherOptions());
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        byte[] input = "AppRook cipher fixture".getBytes(StandardCharsets.UTF_8);

        byte[] ciphertext = initializer.getCipher().encryptWithPublicKey(input, keys.getPublic());
        assertNotNull(ciphertext);
        assertArrayEquals(input, initializer.getCipher().decryptWithPrivateKey(ciphertext, keys.getPrivate()));
    }

    @Test
    void migratesLegacyBlocksWithTheSameKeyPairAfterExplicitOptIn() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        byte[] plaintext = "AppRook migration fixture ".repeat(12).getBytes(StandardCharsets.UTF_8);
        var settings = new JsonObject().put("algorithm", "RSA").put("transformation", OAEP);
        var legacyTool = new CipherInitializer();
        legacyTool.initCipher(CipherOptions.of(settings));
        var legacy = legacyTool.getCipher();

        byte[] oldCiphertext = legacy.encryptWithPublicKey(plaintext, keys.getPublic());
        assertNotNull(oldCiphertext);
        assertEquals(768, oldCiphertext.length);
        var independentLegacyReader = Cipher.getInstance("RSA");
        independentLegacyReader.init(Cipher.DECRYPT_MODE, keys.getPrivate());
        assertArrayEquals(Arrays.copyOf(plaintext, 128), independentLegacyReader.doFinal(oldCiphertext, 0, 256));

        var configuredTool = new CipherInitializer();
        configuredTool.initCipher(CipherOptions.of(settings.put("useConfiguredTransformation", true)));
        var configured = configuredTool.getCipher();
        byte[] recovered = legacy.decryptWithPrivateKey(oldCiphertext, keys.getPrivate());
        assertArrayEquals(plaintext, recovered);
        byte[] migrated = configured.encryptWithPublicKey(recovered, keys.getPublic());
        assertNotNull(migrated);
        assertEquals(oldCiphertext.length, migrated.length);
        var independentConfiguredReader = Cipher.getInstance(OAEP);
        independentConfiguredReader.init(Cipher.DECRYPT_MODE, keys.getPrivate());
        assertArrayEquals(Arrays.copyOf(plaintext, 128), independentConfiguredReader.doFinal(migrated, 0, 256));
        assertArrayEquals(plaintext, configured.decryptWithPrivateKey(migrated, keys.getPrivate()));
        assertArrayEquals(plaintext, legacy.decryptWithPrivateKey(oldCiphertext, keys.getPrivate()));
    }

    @Test
    void simultaneousEncryptionAndDecryptionUseIndependentOperationState() throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var keys = generator.generateKeyPair();
        var initializer = new CipherInitializer();
        initializer.initCipher(CipherOptions.of(new JsonObject().put("algorithm", "RSA")
                .put("transformation", OAEP).put("useConfiguredTransformation", true)));
        var shared = initializer.getCipher();
        byte[] plaintext = "Concurrent cipher fixture ".repeat(20).getBytes(StandardCharsets.UTF_8);
        byte[] original = shared.encryptWithPublicKey(plaintext, keys.getPublic());
        assertNotNull(original);
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var writes = workers.submit(() -> {
                start.await();
                var ciphertexts = new byte[12][];
                for (int i = 0; i < ciphertexts.length; i++) {
                    ciphertexts[i] = shared.encryptWithPublicKey(plaintext, keys.getPublic());
                }
                return ciphertexts;
            });
            var reads = workers.submit(() -> {
                start.await();
                for (int i = 0; i < 12; i++) {
                    assertArrayEquals(plaintext, shared.decryptWithPrivateKey(original, keys.getPrivate()));
                }
                return null;
            });
            start.countDown();
            reads.get(10, TimeUnit.SECONDS);
            for (byte[] ciphertext : writes.get(10, TimeUnit.SECONDS)) {
                assertNotNull(ciphertext);
                assertArrayEquals(plaintext, shared.decryptWithPrivateKey(ciphertext, keys.getPrivate()));
            }
        }
    }

    @Test
    void invalidOptInFailsInsteadOfInstallingTheLegacyCipher() {
        var initializer = new CipherInitializer();
        var options = CipherOptions.of(new JsonObject().put("algorithm", "RSA")
                .put("transformation", "RSA/ECB/NoPadding").put("useConfiguredTransformation", true));
        assertThrows(IllegalArgumentException.class, () -> initializer.initCipher(options));
        assertNull(initializer.getCipher());
    }
}
