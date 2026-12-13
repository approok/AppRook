package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;

class ManagementDemoAssetsIntegrationTest {
    private static final String UI_ROOT = "/com/approok/app/management-ui/";
    private static final byte[] WOFF2 = "wOF2".getBytes(StandardCharsets.US_ASCII);
    private static final List<Font> FONTS = List.of(
            new Font("space-grotesk-latin-wght-normal.woff2",
                    "0640890476fc1198ab4de571fb658de443c4d85b66466ec09534a8737ab1ce9d"),
            new Font("space-grotesk-latin-ext-wght-normal.woff2",
                    "952dddb45d2f96f71cbf3b7f510b24379afc3c89ea02fcf89d377b45d62c0166"),
            new Font("space-mono-latin-400-normal.woff2",
                    "fb4a81a2d0a893e5c38c394a7e716a1cef0b24610a0af49c96f6d529bd66bf2b"),
            new Font("space-mono-latin-ext-400-normal.woff2",
                    "44ad50c760fa8f5b62da3d489edb40adebabaf97988b9b0adbbc3f0be859050a"),
            new Font("space-mono-latin-700-normal.woff2",
                    "2d46bd159b53f55c41167a4f1540a074649464194fd1e416f5b4694a6c0f282c"),
            new Font("space-mono-latin-ext-700-normal.woff2",
                    "52edd9a8959ec3e68d618e2a4757182c0e61bfeea61679850cad8744a68cadf3"));
    private static final Pattern OFL_11 = Pattern.compile("SIL OPEN FONT LICENSE\\s+Version\\s+1\\.1",
            Pattern.CASE_INSENSITIVE);

    @Test
    void servesTheBundledConsoleAndExplicitFontRoutes(@TempDir Path scratch) throws Exception {
        int base = ManagementDemoSetupIT.findPortRange();
        Path run = scratch.resolve("run");
        Path log = scratch.resolve("launcher.log");
        var launcher = ManagementDemoSetupIT.startDemo(base, run, log, Map.of());
        try {
            ManagementDemoSetupIT.awaitReady(launcher, log);
            String origin = "https://127.0.0.1:" + (base + 5);
            URI ui = URI.create(origin + "/mgt/ui/");
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build()) {
                var firstVisit = get(client, ui);
                assertEquals(303, firstVisit.statusCode());
                assertEquals(ui.resolve("setup/"), ui.resolve(firstVisit.headers().firstValue("Location").orElseThrow()));
                var setup = get(client, ui.resolve("setup/"));
                assertEquals(200, setup.statusCode());
                assertFalse(new String(setup.body(), StandardCharsets.UTF_8).contains("management-theme.js"));

                String setupCode = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
                assertEquals(303, ManagementDemoSetupIT.submit(client, origin, setupCode, "asset-admin",
                        UUID.randomUUID().toString()));
                var console = get(client, ui);
                assertEquals(200, console.statusCode());
                assertTrue(new String(console.body(), StandardCharsets.UTF_8).contains("<title>AppRook Management</title>"));
                var policy = console.headers().firstValue("Content-Security-Policy").orElseThrow();
                assertTrue(policy.contains("script-src 'self'"), policy);
                assertTrue(policy.contains("font-src 'self'"), policy);

                assertEquals(401, get(client, URI.create(origin + "/mgt/cluster/overview")).statusCode());
                assertEquals(403, get(client, ui.resolve("asset-not-on-the-resource-list.js")).statusCode());
                assertArrayEquals(WOFF2, Arrays.copyOf(asset(client, ui, "inter-variable.woff2", "font/woff2"), 4));

                assertAll("New Management resources",
                        () -> assertScript(client, ui, "management-theme.js"),
                        () -> assertScript(client, ui, "management-metrics.js"),
                        () -> assertScript(client, ui, "node-presentation.js"),
                        () -> assertAll(FONTS.stream().map(font -> (Executable) () -> assertFont(client, ui, font))));
            }
        } finally {
            ManagementDemoSetupIT.stopDemo(launcher, run);
        }
    }

    @Test
    void bundlesAnOfl11LicenseForEachFontFamily() throws Exception {
        var index = getClass().getResource(UI_ROOT + "index.html");
        assertNotNull(index, "The application must bundle the Management UI");
        if ("file".equals(index.getProtocol())) {
            assertFontLicenses(Path.of(index.toURI()).getParent());
        } else {
            var archive = assertInstanceOf(JarURLConnection.class, index.openConnection());
            try (var jar = FileSystems.newFileSystem(Path.of(archive.getJarFileURL().toURI()))) {
                assertFontLicenses(jar.getPath(UI_ROOT));
            }
        }
    }

    private static void assertFontLicenses(Path ui) throws IOException {
        try (var files = Files.walk(ui)) {
            var candidates = files.filter(Files::isRegularFile).filter(path -> {
                String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                return name.contains("ofl") || name.contains("license") || name.endsWith(".txt");
            }).toList();
            Path grotesk = findLicense(candidates, "space grotesk");
            Path mono = findLicense(candidates, "space mono");
            assertAll("Bundled font license texts",
                    () -> assertNotNull(grotesk, "Space Grotesk OFL 1.1 is missing"),
                    () -> assertNotNull(mono, "Space Mono OFL 1.1 is missing"));
            assertNotEquals(grotesk, mono, "Each font family must have its own license text");
        }
    }

    private static Path findLicense(List<Path> candidates, String family) throws IOException {
        for (Path file : candidates) {
            String content = Files.readString(file);
            boolean identifiesFamily = content.toLowerCase(Locale.ROOT).contains(family)
                    || file.toString().toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ').contains(family);
            if (identifiesFamily && OFL_11.matcher(content).find()) {
                return file;
            }
        }
        return null;
    }

    private static void assertFont(HttpClient client, URI ui, Font font) throws Exception {
        byte[] served = asset(client, ui, font.name(), "font/woff2");
        assertArrayEquals(WOFF2, Arrays.copyOf(served, 4), font.name());
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(served);
        assertEquals(font.digest(), HexFormat.of().formatHex(digest), font.name());
        assertPackagedBytes(font.name(), served);
    }

    private static void assertScript(HttpClient client, URI ui, String name) throws Exception {
        assertPackagedBytes(name, asset(client, ui, name, "text/javascript; charset=utf-8"));
    }

    private static void assertPackagedBytes(String name, byte[] served) throws IOException {
        try (var packaged = ManagementDemoAssetsIntegrationTest.class.getResourceAsStream(UI_ROOT + name)) {
            assertNotNull(packaged, name);
            assertArrayEquals(packaged.readAllBytes(), served, name);
        }
    }

    private static byte[] asset(HttpClient client, URI ui, String name, String contentType) throws Exception {
        var response = get(client, ui.resolve(name));
        assertEquals(200, response.statusCode(), name);
        assertEquals(contentType, response.headers().firstValue("Content-Type").orElse(""), name);
        assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElse(""), name);
        assertTrue(response.body().length > 0, name);
        return response.body();
    }

    private static HttpResponse<byte[]> get(HttpClient client, URI uri) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private record Font(String name, String digest) {
    }
}
