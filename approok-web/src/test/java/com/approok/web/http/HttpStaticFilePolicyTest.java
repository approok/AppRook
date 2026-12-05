package com.approok.web.http;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;

import com.approok.core.json.Json;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.app.RoutingTestSupport;
import com.approok.web.config.HttpServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class HttpStaticFilePolicyTest {
    @TempDir Path directory;

    @Test void configuredMountServesIndexAndNamedAsset() throws Exception {
        Path root = Files.createDirectory(directory.resolve("public"));
        Files.writeString(root.resolve("index.html"), "index");
        Path nested = Files.createDirectories(root.resolve("assets").resolve("assets"));
        Files.writeString(nested.resolve("site.css"), "body {}");
        assertFalse(new HttpServerConfig().isConfineStaticFilesToRoot());
        var config = Json.decodeValue("""
                {"confineStaticFilesToRoot": true}
                """, HttpServerConfig.class);
        assertTrue(config.isConfineStaticFilesToRoot());

        try (var fixture = new RoutingTestSupport(); var client = HttpClient.newHttpClient()) {
            var app = fixture.prepare(new RestAPIApplication("static-root", RoutingTestSupport.config()), "/api");
            app.getEndPointConfig().setConfineStaticFilesToRoot(config.isConfineStaticFilesToRoot());
            app.getEndPointConfig().setHttpPaths(Map.of("/assets", root.toString()));
            RoutingTestSupport.listen(app);
            int port = app.httpServerDiagnostics().sample(app.id(), null).listeners().getFirst().boundAddress().port();
            assertContent(client, port, "/api/assets/", "index");
            assertContent(client, port, "/api/assets/assets/assets/site.css?view=basic", "body {}");
            assertEquals(404, request(client, port, "/api/assets/missing.css").statusCode());
        }
    }

    @Test void configuredFileAndSiblingUsePathBoundaries() throws IOException {
        Path root = Files.createDirectory(directory.resolve("public"));
        Path page = Files.writeString(root.resolve("home.html"), "home");
        Path sibling = Files.createDirectory(directory.resolve("public-shared"));
        Path outside = Files.writeString(sibling.resolve("shared.css"), "synthetic asset");

        assertEquals(page.toRealPath(), HttpStaticFileHandler.resolveConfinedFile(page, ""));
        assertThrows(IOException.class, () -> HttpStaticFileHandler.resolveConfinedFile(page, "other.html"));
        assertThrows(AccessDeniedException.class, () -> HttpStaticFileHandler.resolveConfinedFile(root, outside.toString()));
    }

    @Test void confinementChecksSymlinkTargetsAndDirectoryIndexes() throws IOException {
        Path root = Files.createDirectory(directory.resolve("public"));
        Path shared = Files.createDirectory(directory.resolve("shared"));
        Path internal = Files.writeString(root.resolve("internal.css"), "internal");
        Path external = Files.writeString(shared.resolve("shared.css"), "synthetic asset");
        Path nested = Files.createDirectory(root.resolve("docs"));

        linkOrSkip(root.resolve("inside.css"), internal);
        linkOrSkip(root.resolve("outside.css"), external);
        linkOrSkip(nested.resolve("index.html"), external);
        Path mountedRoot = directory.resolve("public-mount");
        linkOrSkip(mountedRoot, root);

        assertEquals(internal.toRealPath(), HttpStaticFileHandler.resolveConfinedFile(mountedRoot, "inside.css"));
        assertThrows(AccessDeniedException.class, () -> HttpStaticFileHandler.resolveConfinedFile(root, "outside.css"));
        assertThrows(AccessDeniedException.class, () -> HttpStaticFileHandler.resolveConfinedFile(root, "docs"));
    }

    private static void linkOrSkip(Path link, Path target) {
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException unavailable) {
            assumeTrue(false, () -> "Symbolic link creation unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    private static void assertContent(HttpClient client, int port, String path, String expected) throws Exception {
        var response = request(client, port, path);
        assertEquals(200, response.statusCode());
        assertEquals(expected, response.body());
    }

    private static HttpResponse<String> request(HttpClient client, int port, String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
