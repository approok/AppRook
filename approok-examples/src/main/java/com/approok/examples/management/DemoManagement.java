package com.approok.examples.management;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;

import com.approok.core.app.AppRookConfig;
import com.approok.examples.support.LoopbackTls;
import com.approok.management.ManagementApplication;
import com.approok.web.config.HttpServerConfig;

/** Configures the native Management application and its loopback TLS identity. */
final class DemoManagement {

    private static final String HOST = "127.0.0.1";
    private static final String ROOT_PATH = "/mgt";
    // The clustered telemetry store selects its management node by this name.
    static final String NODE_NAME = "wilabs-management";
    static final String USER_FILE = "management-user.wli";
    static final String SETUP_CODE_FILE = USER_FILE + ".setup-code";

    private DemoManagement() {
    }

    static ManagementApplication create(String name, AppRookConfig runtime, int httpPort, Path runDirectory, Clock calendar)
            throws Exception {
        Path userFile = runDirectory.resolve(USER_FILE);
        Path publicCertificate = runDirectory.resolve("management-cert.pem");

        LoopbackTls tls = LoopbackTls.create(runDirectory.resolve("management-tls"));
        try {
            tls.writeCertificatePem(publicCertificate);

            var app = new ManagementApplication(name, runtime) {
                @Override public Clock telemetryCalendarClock() { return calendar; }
            };
            var management = app.getManagementConfig();
            management.setManagementHost(HOST);
            management.setManagementPort(httpPort);
            management.setApiRootPath(ROOT_PATH);
            management.setUserFile(userFile.toAbsolutePath().toString());
            String retentionMs = System.getenv("APPROOK_DEMO_TELEMETRY_RETENTION_MS");
            if (retentionMs != null) {
                management.setTelemetryRetentionMs(Long.parseLong(retentionMs));
            }
            String maxRecords = System.getenv("APPROOK_DEMO_TELEMETRY_MAX_RECORDS");
            if (maxRecords != null) {
                management.setTelemetryMaxRecords(Integer.parseInt(maxRecords));
            }

            var endpoint = HttpServerConfig.of(HOST, httpPort, ROOT_PATH);
            endpoint.setWorkerThreads(1);
            endpoint.setSsl(true);
            endpoint.setSslConfiguration(tls.serverConfig());
            app.setEndPointConfig(endpoint);

            return app;
        } catch (Exception failure) {
            try {
                tls.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    static void writePrivate(Path path, String content) throws IOException {
        writePrivate(path, content.getBytes(StandardCharsets.UTF_8));
    }

    static void writePrivate(Path path, byte[] content) throws IOException {
        if (Files.getFileStore(path.toAbsolutePath().getParent()).supportsFileAttributeView("posix")) {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(path);
        }
        try {
            var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
            if (acl != null) {
                AclEntry owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
                acl.setAcl(List.of(owner));
            }
            Files.write(path, content, StandardOpenOption.WRITE);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
