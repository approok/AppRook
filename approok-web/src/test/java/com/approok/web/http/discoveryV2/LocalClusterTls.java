package com.approok.web.http.discoveryV2;

import com.approok.core.SslConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import static org.junit.jupiter.api.Assertions.*;

/** Ephemeral PKCS12 stores with independent member URIs and a shared test trust store. */
final class LocalClusterTls {
    final String clusterId = UUID.randomUUID().toString();
    private final String password = UUID.randomUUID().toString();
    private final Path directory;
    private final Path trustFile;
    private final KeyStore trust = KeyStore.getInstance("PKCS12");
    final Path coordinator;
    final Path member;

    LocalClusterTls(Path directory) throws Exception {
        this.directory = directory;
        trustFile = directory.resolve("trust.p12");
        trust.load(null, null);
        coordinator = identity("coordinator", clusterId);
        member = identity("member", clusterId);
    }

    Path identity(String name, String cluster) throws Exception {
        Path path = directory.resolve(name + ".p12");
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", name, "-dname", "CN=" + name, "-keyalg", "EC", "-groupname", "secp256r1",
                "-ext", "SAN=ip:127.0.0.1,dns:localhost,uri:urn:approok:cluster:" + cluster + ":member:" + UUID.randomUUID(),
                "-validity", "2", "-storetype", "PKCS12", "-keystore", path.toString(), "-storepass", password,
                "-noprompt").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        trust.setCertificateEntry(name, load(path).getCertificate(name));
        try (var output = Files.newOutputStream(trustFile)) {
            trust.store(output, password.toCharArray());
        }
        return path;
    }

    private KeyStore load(Path path) throws Exception {
        var keys = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(path)) {
            keys.load(input, password.toCharArray());
        }
        return keys;
    }

    SslConfig settings(Path identity) {
        return SslConfig.create(identity, password, "PKCS12", trustFile, password, "PKCS12").setSsl(true);
    }

    SSLContext client(Path identity) throws Exception {
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(trust);
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        if (identity != null) km.init(load(identity), password.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(identity == null ? null : km.getKeyManagers(), tm.getTrustManagers(), null);
        return context;
    }
}
