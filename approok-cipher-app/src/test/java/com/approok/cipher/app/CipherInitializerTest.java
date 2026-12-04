package com.approok.cipher.app;

import com.approok.security.CipherOptions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class CipherInitializerTest {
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
}
