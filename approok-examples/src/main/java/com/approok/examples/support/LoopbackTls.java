package com.approok.examples.support;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateEncodingException;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.approok.core.SslConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.web.config.HttpClientConfig;

/** Generates a short-lived loopback server identity and a certificate-only trust store. */
public final class LoopbackTls implements AutoCloseable {

    private static final String ALIAS = "approok-example";
    private static final String STORE_TYPE = "PKCS12";
    private static final String PASSWORD_ENV = "APPROOK_EXAMPLE_TLS_PASSWORD";

    private final Path directory;
    private final Path keyStore;
    private final Path trustStore;
    private final Path keytoolLog;
    private final String password = UUID.randomUUID().toString();
    private Certificate certificate;

    private LoopbackTls(Path directory) {
        this.directory = directory;
        keyStore = directory.resolve("server.p12");
        trustStore = directory.resolve("trust.p12");
        keytoolLog = directory.resolve("keytool.log");
    }

    /**
     * Generates TLS material in a new temporary directory.
     *
     * @return the generated TLS material, which deletes the directory when closed
     * @throws Exception if the directory or TLS material cannot be created
     */
    public static LoopbackTls create() throws Exception {
        return provision(Files.createTempDirectory("approok-example-tls-"));
    }

    /**
     * Generates TLS material in a new directory within the caller's example run.
     *
     * @param directory new directory whose parent already exists
     * @return the generated TLS material, which deletes the directory when closed
     * @throws Exception if the directory or TLS material cannot be created
     */
    public static LoopbackTls create(Path directory) throws Exception {
        Path parent = directory.toAbsolutePath().getParent();
        Path created = Files.getFileStore(parent).supportsFileAttributeView("posix")
                ? Files.createDirectory(directory,
                        PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                : Files.createDirectory(directory);
        return provision(created);
    }

    private static LoopbackTls provision(Path directory) throws Exception {
        var tls = new LoopbackTls(directory.toAbsolutePath().normalize());
        try {
            var acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
            if (acl != null) {
                AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                        .setFlags(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
                acl.setAcl(List.of(owner));
            }
            tls.generateKeyStore();
            tls.createTrustStore();
            return tls;
        } catch (Exception failure) {
            try {
                tls.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    /** {@return TLS settings for the example server using this identity} */
    public SslConfig serverConfig() {
        SslConfig config = SslConfig.create(keyStore, password, STORE_TYPE, trustStore, password, STORE_TYPE);
        config.setKeyStoreAlias(ALIAS);
        return config.setSsl(true);
    }

    /**
     * Enables verification of the example server's certificate and host name.
     *
     * @param client HTTP client settings to update
     */
    public void configureClient(HttpClientConfig client) {
        client.setSsl(true);
        client.setTrustAll(false);
        client.setHostnameVerification(true);
        client.setTrustStoreConfig(new PfxConfig().setKeySotoreFile(trustStore).setPassword(password));
    }

    /**
     * Creates a JDK client context that trusts only the generated loopback certificate.
     *
     * @return a trust context for clients that perform TLS hostname verification
     * @throws IOException if the trust store cannot be read
     * @throws GeneralSecurityException if the trust managers cannot be created
     */
    public SSLContext clientContext() throws IOException, GeneralSecurityException {
        var store = KeyStore.getInstance(STORE_TYPE);
        try (var input = Files.newInputStream(trustStore)) {
            store.load(input, password.toCharArray());
        }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        var context = SSLContext.getInstance("TLS");
        context.init(null, managers.getTrustManagers(), null);
        return context;
    }

    /**
     * Exports the public certificate as a PEM trust anchor for this run.
     *
     * @param target new certificate file
     * @throws IOException if the file cannot be written
     * @throws CertificateEncodingException if the certificate cannot be encoded
     */
    public void writeCertificatePem(Path target) throws IOException, CertificateEncodingException {
        String encoded = Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(certificate.getEncoded());
        String pem = "-----BEGIN CERTIFICATE-----\n" + encoded + "\n-----END CERTIFICATE-----\n";
        Files.writeString(target, pem, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private void generateKeyStore() throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
        Path keytool = Path.of(System.getProperty("java.home"), "bin", executable);
        var command = new ProcessBuilder(keytool.toString(),
                "-genkeypair", "-alias", ALIAS, "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1",
                "-validity", "2", "-storetype", STORE_TYPE, "-keystore", keyStore.toString(),
                "-storepass:env", PASSWORD_ENV, "-keypass:env", PASSWORD_ENV, "-noprompt")
                .redirectErrorStream(true)
                .redirectOutput(keytoolLog.toFile());
        command.environment().put(PASSWORD_ENV, password);
        Process process = command.start();
        try {
            if (!process.waitFor(20, TimeUnit.SECONDS)) {
                throw new IOException("Timed out generating the loopback HTTPS certificate");
            }
            if (process.exitValue() != 0) {
                throw new IOException("JDK keytool failed to generate the loopback certificate"
                        + System.lineSeparator() + Files.readString(keytoolLog));
            }
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private void createTrustStore() throws Exception {
        char[] storePassword = password.toCharArray();
        KeyStore server = KeyStore.getInstance(STORE_TYPE);
        try (var input = Files.newInputStream(keyStore)) {
            server.load(input, storePassword);
        }
        certificate = server.getCertificate(ALIAS);
        KeyStore trust = KeyStore.getInstance(STORE_TYPE);
        trust.load(null, storePassword);
        trust.setCertificateEntry(ALIAS, certificate);
        try (var output = Files.newOutputStream(trustStore)) {
            trust.store(output, storePassword);
        }
    }

    @Override
    public void close() throws IOException {
        Files.deleteIfExists(keytoolLog);
        Files.deleteIfExists(trustStore);
        Files.deleteIfExists(keyStore);
        Files.deleteIfExists(directory);
    }
}
