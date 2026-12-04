package com.approok.auth;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.approok.core.json.JsonObject;

/** Atomically persists one application's connections on its owning worker. */
final class OAuthConnectionStore implements AutoCloseable {
    private static final byte VERSION = 1;
    private static final int NONCE_BYTES = 12;
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path file;
    private final SecretKeySpec key;
    private final byte[] namespace;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private Map<String, Entry> connections;

    OAuthConnectionStore(Path file, String encodedKey, String namespace) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        Path parent = absolute.getParent();
        if (parent == null) throw new IllegalArgumentException("OAuth storageFile must name a file");
        byte[] decoded = Base64.getDecoder().decode(encodedKey);
        try {
            if (decoded.length != 32) throw new IllegalArgumentException("OAuth storageKey must encode 32 bytes");
            this.key = new SecretKeySpec(decoded, "AES");
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
        this.namespace = namespace.getBytes(StandardCharsets.UTF_8);
        Files.createDirectories(parent);
        this.file = parent.toRealPath().resolve(absolute.getFileName());
        Path lockFile = this.file.resolveSibling(this.file.getFileName() + ".lock");
        lockChannel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            lock = lockChannel.tryLock();
            if (lock == null) throw new IOException("OAuth connection store is already in use");
            connections = read();
        } catch (IOException | RuntimeException failure) {
            try {
                lockChannel.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    Tokens get(String user) {
        Entry entry = connections.get(user);
        return entry == null ? null : entry.tokens();
    }

    boolean revocationPending(String user) {
        Entry entry = connections.get(user);
        return entry != null && entry.revocationToken() != null;
    }

    void put(String user, Tokens tokens) throws IOException {
        var next = new HashMap<>(connections);
        next.put(user, new Entry(tokens, null));
        save(next);
    }

    void remove(String user) throws IOException {
        if (!connections.containsKey(user)) return;
        var next = new HashMap<>(connections);
        next.remove(user);
        save(next);
    }

    String startRevocation(String user) throws IOException {
        Entry entry = connections.get(user);
        if (entry == null) return null;
        if (entry.revocationToken() != null) return entry.revocationToken();
        String refresh = entry.tokens().refresh();
        var next = new HashMap<>(connections);
        next.put(user, new Entry(null, refresh));
        save(next);
        return refresh;
    }

    private Map<String, Entry> read() throws IOException {
        if (!Files.exists(file)) return Map.of();
        if (Files.size(file) > MAX_BYTES) throw new IOException("OAuth connection store is too large");
        byte[] encoded = Files.readAllBytes(file);
        if (encoded.length < 1 + NONCE_BYTES + 16 || encoded[0] != VERSION) {
            throw new IOException("Invalid OAuth connection store format");
        }
        byte[] nonce = Arrays.copyOfRange(encoded, 1, 1 + NONCE_BYTES);
        try {
            byte[] plain = cipher(Cipher.DECRYPT_MODE, nonce).doFinal(encoded, 1 + NONCE_BYTES,
                    encoded.length - 1 - NONCE_BYTES);
            try {
                JsonObject document = new JsonObject(new String(plain, StandardCharsets.UTF_8));
                var result = new HashMap<String, Entry>();
                for (String owner : document.fieldNames()) {
                    JsonObject entry = document.getJsonObject(owner);
                    String revocationToken = entry.getString("revocationToken");
                    if (revocationToken != null) {
                        result.put(owner, new Entry(null, revocationToken));
                    } else {
                        var tokens = new Tokens(entry.getString("access"), entry.getString("refresh"),
                                ((Number) entry.getValue("expiresAt")).longValue());
                        result.put(owner, new Entry(tokens, null));
                    }
                }
                return Map.copyOf(result);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (GeneralSecurityException | RuntimeException invalid) {
            throw new IOException("Cannot read OAuth connection store", invalid);
        }
    }

    private void save(Map<String, Entry> next) throws IOException {
        var document = new JsonObject();
        next.forEach((user, entry) -> {
            var value = new JsonObject();
            if (entry.revocationToken() != null) {
                value.put("revocationToken", entry.revocationToken());
            } else {
                Tokens tokens = entry.tokens();
                value.put("access", tokens.access()).put("refresh", tokens.refresh()).put("expiresAt", tokens.expiresAt());
            }
            document.put(user, value);
        });
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        byte[] plain = document.encode().getBytes(StandardCharsets.UTF_8);
        byte[] ciphertext;
        try {
            if (plain.length > MAX_BYTES - 1 - NONCE_BYTES - 16) throw new IOException("OAuth connection store is full");
            ciphertext = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(plain);
        } catch (GeneralSecurityException failure) {
            throw new IOException("Cannot encrypt OAuth connection store", failure);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
        var stored = ByteBuffer.allocate(1 + NONCE_BYTES + ciphertext.length).put(VERSION).put(nonce).put(ciphertext);
        stored.flip();
        Path staging = Files.createTempFile(file.getParent(), "oauth-connections-", ".tmp");
        try {
            try (var channel = FileChannel.open(staging, StandardOpenOption.WRITE)) {
                while (stored.hasRemaining()) channel.write(stored);
                channel.force(true);
            }
            Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            connections = Map.copyOf(next);
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private Cipher cipher(int mode, byte[] nonce) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(namespace);
        cipher.updateAAD(new byte[] { VERSION });
        return cipher;
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            lockChannel.close();
        }
    }

    /**
     * Holds the tokens associated with one stored connection.
     */
    record Tokens(String access, String refresh, long expiresAt) {
        @Override public String toString() {
            return "OAuth connection tokens";
        }
    }

    /**
     * Associates stored calendar credentials with their connection metadata.
     */
    private record Entry(Tokens tokens, String revocationToken) {
        @Override public String toString() {
            return "OAuth connection entry";
        }
    }
}
