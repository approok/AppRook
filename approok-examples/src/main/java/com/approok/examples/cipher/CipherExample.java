package com.approok.examples.cipher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.Base64;

import com.approok.examples.support.ExampleSupport;
import com.approok.security.Cipher;

/** Encrypts and decrypts UTF-8 text with AppRook's RSA cipher wrapper. */
public final class CipherExample {
    private static final String CONFIG = "/examples/cipher/cipher.json";
    private static final String TRANSFORMATION = "RSA/ECB/OAEPWithSHA-256AndMGF1Padding";

    private CipherExample() {
    }

    /**
     * Generates a fresh RSA key pair and encrypts the configured text. Encodes the ciphertext
     * as Base64, then decodes and decrypts it. Checks the recovered bytes and decoded text.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws IOException if the settings cannot be read
     * @throws GeneralSecurityException if cipher setup, encryption, or verification fails
     */
    public static void main(String[] args) throws IOException, GeneralSecurityException {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        if (!(settings.getValue("text") instanceof String text) || text.isEmpty()) {
            throw new IllegalArgumentException("Set text to a non-empty string");
        }

        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        var cipher = new Cipher(generator.generateKeyPair());
        if (cipher.init(TRANSFORMATION) == null) {
            throw new GeneralSecurityException("Could not initialize " + TRANSFORMATION);
        }

        byte[] original = text.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted = cipher.encryptWithPublicKey(original);
        if (encrypted == null || encrypted.length == 0) {
            throw new GeneralSecurityException("AppRook did not produce ciphertext");
        }
        String encoded = Base64.getEncoder().encodeToString(encrypted);

        byte[] decrypted = cipher.decrypt(Base64.getDecoder().decode(encoded));
        if (!Arrays.equals(original, decrypted) || !text.equals(new String(decrypted, StandardCharsets.UTF_8))) {
            throw new GeneralSecurityException("The decrypted text differs from the input");
        }

        System.out.println("Transformation = " + TRANSFORMATION);
        System.out.println("Ciphertext (Base64) = " + encoded);
        System.out.printf("Verified %d bytes of UTF-8 text%n", decrypted.length);
        System.out.println("Cipher round trip verified byte for byte");
    }
}
