package com.approok.app;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.documentation.ChannelSources.Entry;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.defaults.SystemDefaults;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.core.worker.QueueWorker;
import com.approok.testkit.WilabsClusterTestLauncher;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.netty.handler.codec.http.HttpMethod;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises a real discovery listener and a second process identity on the cluster transport. */
class DiscoveryDocsIT {
    private static final ObjectMapper JSON = new ObjectMapper();
    private HttpClient client = HttpClient.newHttpClient();
    @TempDir Path temporary;
    private final String clusterId = java.util.UUID.randomUUID().toString();
    private String base;

    @Test void servesPackagedAssetsAndRefreshesDocumentsFromCurrentMembers() throws Exception {
        int port = port();
        var app = build(port, ignored -> {});
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            assertEquals(307,get("").statusCode());
            var index = get("/");
            assertTrue(index.body().contains("İletişim kataloğu"));
            assertTrue(index.body().contains("href=\"./theme.css\""));
            assertTrue(index.headers().firstValue("Content-Security-Policy").orElseThrow().contains("font-src 'self'"));
            assertTrue(get("/styles.css").body().contains("var(--ar-brand)"));
            assertSharedAsset("theme.css", "text/css; charset=utf-8");
            assertSharedAsset("inter-variable.woff2", "font/woff2");
            assertTrue(get("/catalog.js").body().contains("api/v1/channels"));
            assertEquals(4,JSON.readTree(get("/examples.json").body()).size());
            assertEquals(404,get("/absent").statusCode());
            assertEquals(405,client.send(HttpRequest.newBuilder(URI.create(base+"/api/v1/channels"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString()).statusCode());
            var doc = ChannelDocument.builder("Faturayı düzenle")
                    .input(in -> in.payload("application/json",Invoice.class,true,"{\"id\":\"INV-42\"}"))
                    .response("NOT_FOUND","Fatura bulunamadı")
                    .exception(IllegalArgumentException.class,"NOT_FOUND","Fatura numarası geçersiz").build();
            app.eventBus().consumer("invoice.local", doc, ignored -> {});
            assertEquals(1,list("scope=local").path("total").asInt());
            checkListenerAndWorkerDocuments(app, doc);
            try (var peer = WilabsClusterTestLauncher.startClusterNode("approok-docs","billing",
                    SocketAddress.inetSocketAddress(port,"127.0.0.1"),SocketAddress.inetSocketAddress(port(),"127.0.0.1"))) {
                peer.app().eventBus().consumer("invoice.issue",doc, ignored -> {});
                JsonNode rows = awaitCount("scope=cluster&q=invoice.issue",1);
                var row = rows.path("entries").get(0);
                assertEquals("billing",row.path("sources").get(0).path("nodeName").asText());
                var detail = JSON.readTree(get("/api/v1/channel?id="+row.path("id").asText()+"&variant="+row.path("variant").asText()).body());
                assertEquals("NOT_FOUND",detail.path("exceptions").get(0).path("responseCode").asText());
                assertEquals("string",detail.at("/input/payload/schema/properties/id/type").asText());
                assertEquals("{\"id\":\"INV-42\"}",detail.at("/input/payload/example").asText());
                assertEquals(0,list("scope=local&q=invoice.issue").path("total").asInt());
                peer.app().eventBus().removeConsumer("invoice.issue");
                awaitCount("scope=cluster&q=invoice.issue",0);
            }
            awaitCount("scope=cluster",1);
            WilabsClusterTestLauncher.<Void>await(app.cluster()::stop);
            try (var probe = new java.net.Socket()) {
                assertThrows(java.net.ConnectException.class,
                        () -> probe.connect(new java.net.InetSocketAddress("127.0.0.1", port), 1000));
            }
        }
    }

    @Test void networkAuthorityRequiresAnEncryptedListener() throws Exception {
        var app = build(port(), spi -> spi.getJsonObject("documentation")
                .put("access", new JsonObject().put("requiredAuthority","role:docs-reader")));
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            assertFallsThroughToDiscovery();
            assertTrue(get("/api/v1/channels").statusCode() >= 400);
        }
    }

    @Test void accessPolicyCoversTheUiAndApiOnTheSelectedListener() throws Exception {
        int port = port();
        var tls = configureTestCertificate();
        var app = build(port, spi -> {
            spi.getJsonObject("httpDiscoveryServerConfig").put("ssl",true).put("sslConfiguration",tls);
            spi.getJsonObject("documentation").put("path", "/catalog")
                    .put("access", new JsonObject().put("requiredAuthority","role:docs-reader"));
        });
        String reader = java.util.UUID.randomUUID().toString();
        String viewer = java.util.UUID.randomUUID().toString();
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            base = "https://127.0.0.1:" + port + "/dsc/docs";
            assertFallsThroughToDiscovery();
            base = "https://127.0.0.1:" + port + "/dsc/catalog";
            app.eventBus().consumer(SystemDefaults.DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS, message -> {
                var payload = message.getPayload();
                JsonObject check;
                try { check = payload.toJsonObject(); }
                finally { payload.release(); }
                if (check.getJsonArray("clientHost").size() != 1) { message.replyFail("Unexpected client hosts"); return; }
                String token = check.getString("token");
                if (!reader.equals(token) && !viewer.equals(token)) { message.replyFail("Unknown token"); return; }
                var permission = new JsonObject().put("type","role").put("value",reader.equals(token) ? "docs-reader" : "viewer");
                message.replySuccess(new JsonObject().put("valid",true).put("header",new JsonObject())
                        .put("feature",new JsonObject().put("expiresAt",System.currentTimeMillis()+60000).put("issuedAt",0L))
                        .put("claim",new JsonObject().put("permissions",new JsonArray().add(permission))));
            });
            for (String path : List.of("/", "/styles.css", "/theme.css", "/inter-variable.woff2",
                    "/catalog.js", "/examples.json", "/api/v1/channels")) {
                assertEquals(401, get(path).statusCode(), path);
                assertEquals(401, getWithToken(path,viewer).statusCode(), path);
                assertEquals(200, getWithToken(path,reader).statusCode(), path);
            }
        }
    }

    private void assertSharedAsset(String name, String contentType) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/" + name)).timeout(Duration.ofSeconds(4)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode(), name);
        assertEquals(contentType, response.headers().firstValue("Content-Type").orElseThrow(), name);
        try (var resource = DiscoveryDocsIT.class.getResourceAsStream("/com/approok/web/ui-theme/" + name)) {
            assertNotNull(resource, name);
            assertArrayEquals(resource.readAllBytes(), response.body(), name);
        }
    }

    private HttpResponse<String> getWithToken(String path, String token) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(4))
                .header("Authorization","Bearer "+token).header("Via","catalog-proxy").GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private JsonObject configureTestCertificate() throws Exception {
        String password = java.util.UUID.randomUUID().toString();
        Path store = temporary.resolve("discovery.jks");
        Path peer = temporary.resolve("reader.jks");
        for (Path file : java.util.List.of(store, peer)) {
            String member = "urn:approok:cluster:" + clusterId + ":member:" + java.util.UUID.randomUUID();
            var keytool = Path.of(System.getProperty("java.home"), "bin",
                    System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool");
            var generate = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "member", "-keyalg", "RSA",
                    "-dname", "CN=" + file.getFileName(), "-ext", "SAN=ip:127.0.0.1,uri:" + member,
                    "-validity","2","-storetype","JKS", "-keystore",file.toString(), "-storepass",password,
                    "-keypass",password,"-noprompt").redirectErrorStream(true)
                    .redirectOutput(temporary.resolve("keytool.log").toFile()).start();
            try {
                assertTrue(generate.waitFor(20, SECONDS));
                assertEquals(0, generate.exitValue());
            } finally {
                if (generate.isAlive()) generate.destroyForcibly();
            }
        }
        var trust = java.security.KeyStore.getInstance("JKS");
        try (var input = Files.newInputStream(store)) { trust.load(input,password.toCharArray()); }
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(trust);
        var reader = java.security.KeyStore.getInstance("JKS");
        try (var input = Files.newInputStream(peer)) { reader.load(input,password.toCharArray()); }
        var keys = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        keys.init(reader, password.toCharArray());
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(keys.getKeyManagers(), managers.getTrustManagers(), null);
        client = HttpClient.newBuilder().sslContext(ssl).build();
        var trusted = java.security.KeyStore.getInstance("JKS");
        trusted.load(null, null);
        trusted.setCertificateEntry("reader", reader.getCertificate("member"));
        Path bundle = temporary.resolve("trust.jks");
        try (var output = Files.newOutputStream(bundle)) { trusted.store(output, password.toCharArray()); }
        return new JsonObject().put("ssl",true).put("keyStoreFilePath",store.toString()).put("keyStorePassword",password)
                .put("trustStoreFilePath",bundle.toString()).put("trustStorePassword",password).put("disabledTrustManager",false);
    }

    @Test void disabledDocumentationLeavesDiscoveryAvailable() throws Exception {
        int port = port();
        var app = build(port, spi -> spi.getJsonObject("documentation").put("enabled", false));
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            assertFallsThroughToDiscovery();
            var probe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/dsc/discoveryRequest"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"clusterName\":\"approok-docs\"}")).build();
            assertEquals(200,client.send(probe,HttpResponse.BodyHandlers.ofString()).statusCode());
        }
    }

    private void assertFallsThroughToDiscovery() throws Exception {
        var unregistered = client.send(HttpRequest.newBuilder(URI.create(base.substring(0, base.lastIndexOf('/'))
                + "/unregistered-route")).GET().build(), HttpResponse.BodyHandlers.ofString());
        var docs = get("/");
        assertTrue(unregistered.statusCode() >= 400);
        assertEquals(unregistered.statusCode(), docs.statusCode());
        assertFalse(docs.body().contains("İletişim kataloğu"));
    }

    private EventBusApplication build(int port, java.util.function.Consumer<JsonObject> customize) throws Exception {
        var config = new JsonObject(Files.readString(Path.of("configs/DiscoveryDocs.json")));
        config.getJsonObject("clusterConfig").getJsonObject("discoverySpiConfig")
                .getJsonObject("httpDiscoveryServerConfig").put("port", port);
        int commPort = port();
        config.getJsonObject("clusterConfig").getJsonObject("communicationSpiConfig")
                .getJsonObject("localAddress").put("port", commPort);
        base = "http://127.0.0.1:" + port + "/dsc/docs";
        customize.accept(config.getJsonObject("clusterConfig").getJsonObject("discoverySpiConfig"));
        var cluster = config.getJsonObject("clusterConfig");
        var tls = cluster.getJsonObject("discoverySpiConfig").getJsonObject("httpDiscoveryServerConfig")
                .getJsonObject("sslConfiguration");
        if (tls == null) config.getJsonObject("appRookConfig").put("securityProfile", "Development");
        else cluster.put("clusterId", clusterId).put("sslConfiguration", tls);
        var wrapper = new AbstractApplication() {
            public void built(WiApplication app) {}
            public void deployed(WiApplication app) {}
            public void stop(Handler<AsyncResult<Void>> done) {}
            public void onBuildException(Throwable error) {throw new AssertionError(error);}
        };
        var initializer = new ApplicationInitializer(new String[0],wrapper);
        initializer.setConfig(config); wrapper.setConfig(config); initializer.build();
        return (EventBusApplication)wrapper.getApplication();
    }

    private record Invoice(String id) {}

    @Test void remoteSnapshotLeavesTheTransportFreeAndRejectsOversizedFrames() throws Exception {
        int port = port();
        var app = build(port, spi -> spi.getJsonObject("documentation").put("enabled",false));
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            try (var peer = WilabsClusterTestLauncher.startClusterNode("approok-docs","large-source",
                    SocketAddress.inetSocketAddress(port,"127.0.0.1"),SocketAddress.inetSocketAddress(port(),"127.0.0.1"))) {
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                String description = "<EOM>" + "A".repeat(256 * 1024);
                var document = ChannelDocument.builder("Large contract").description(description).build();
                var remove = peer.app().channelSources().register(() -> {
                    entered.countDown();
                    try { if (!release.await(12,SECONDS)) throw new AssertionError("TCP catalog worker still blocked"); }
                    catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                    return Stream.of(new Entry("tcp","ledger","handler","large",document));
                });
                var node = app.cluster().getNodes().get(peer.app().id());
                peer.app().messaging().setClusterMessageReceiver(msg -> {
                    msg.setCode(TcpMessageCode.TCP_COM_RESPONSE);
                    msg.replySuccess("pong");
                });
                try {
                    var catalog = send(app,node,TcpMessageCode.TCP_CHANNEL_DOCUMENTS);
                    assertTrue(entered.await(4,SECONDS));
                    var ping = send(app,node,TcpMessageCode.TCP_COM_REQUEST).get(3,SECONDS);
                    assertTrue(ping.succeeded());
                    assertEquals("pong",ping.toString());
                    release.countDown();
                    var response = catalog.get(6,SECONDS);
                    assertTrue(response.succeeded());
                    assertEquals(description,JSON.readTree(response.toString()).at("/entries/0/description").asText());
                } finally { release.countDown(); remove.run(); }
                peer.app().eventBus().consumer("large",ChannelDocument.builder("Oversized contract")
                        .description("A".repeat(1024 * 1024)).build(), ignored -> {});
                var rejected = send(app,node,TcpMessageCode.TCP_CHANNEL_DOCUMENTS).get(5,SECONDS);
                assertTrue(rejected.failed());
                assertTrue(rejected.isTerminated());
                assertEquals("Channel snapshot exceeds 1 MiB",rejected.cause().getMessage());
            }
        }
    }

    private CompletableFuture<AbstractInteractMessage> send(EventBusApplication app, ClusterNode node, int code) {
        var done = new CompletableFuture<AbstractInteractMessage>();
        var payload = new JsonObject().toBuffer();
        try { app.cluster().getCommunicationSpi().send(node,new TCPMessage(payload).setCode(code),9000,done::complete); }
        finally { payload.release(); }
        return done;
    }

    /** Counts encodes so an unchanged snapshot can be distinguished from an equivalent rebuilt one. */
    private record ObservedDocument(ChannelDocument document, AtomicInteger encodes) implements ChannelDocument {
        public String summary() { encodes.incrementAndGet(); return document.summary(); }
        public String description() { return document.description(); }
        public List<String> tags() { return document.tags(); }
        public MessageDoc input() { return document.input(); }
        public List<ResponseDoc> responses() { return document.responses(); }
        public List<ExceptionDoc> exceptions() { return document.exceptions(); }
    }

    @Test void slowCatalogKeepsDiscoveryResponsiveAndShedsExcessReads() throws Exception {
        int port = port();
        var app = build(port, ignored -> {});
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var doc = new ObservedDocument(ChannelDocument.builder("Slow source").build(), new AtomicInteger());
        try (var discovery = new WilabsClusterTestLauncher.StartedApp(app)) {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            var remove = app.channelSources().register(() -> {
                entered.countDown();
                try { if (!release.await(15, SECONDS)) throw new AssertionError("Catalog worker still blocked"); }
                catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
                return Stream.of(new Entry("tcp", "ledger", "handler", "slow", doc));
            });
            try {
                var request = HttpRequest.newBuilder(URI.create(base+"/api/v1/channels")).GET().build();
                var first = client.sendAsync(request,HttpResponse.BodyHandlers.ofString());
                assertTrue(entered.await(5, SECONDS));
                var probe = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/dsc/discoveryRequest"))
                        .timeout(Duration.ofSeconds(3)).header("Content-Type","application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{\"clusterName\":\"approok-docs\"}")).build();
                assertEquals(200,client.send(probe,HttpResponse.BodyHandlers.discarding()).statusCode());
                var reads = java.util.stream.IntStream.range(0, 16)
                        .mapToObj(i -> client.sendAsync(request,HttpResponse.BodyHandlers.discarding())).toList();
                var overflow = (HttpResponse<?>)CompletableFuture.anyOf(reads.toArray(CompletableFuture[]::new)).get(5, SECONDS);
                assertEquals(503,overflow.statusCode());
                assertTrue(overflow.headers().firstValue("Retry-After").isPresent());
                release.countDown();
                assertEquals(200,first.get(5, SECONDS).statusCode());
                CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).get(8,SECONDS);
                assertEquals(1,list("scope=local").path("total").asInt());
                assertEquals(1,doc.encodes().get());
            } finally {
                release.countDown();
                remove.run();
            }
        }
    }

    private void checkListenerAndWorkerDocuments(EventBusApplication app, ChannelDocument doc) throws Exception {
        var tcp = new TCPServer(app,
                new TCPServerConfig().setHost("127.0.0.1").setPort(0));
        tcp.onClientConnected(Map.of("ledger.post", doc), ignored -> {});
        var http = new HttpServer(app,"127.0.0.1",0);
        var router = new HttpRouter(app);
        router.route("invoices","invoices",HttpMethod.GET)
                .document(doc).handler(ctx -> ctx.response().end());
        http.requestHandler(router);
        var worker = QueueWorker.create(app,"billing-worker",1,1000,1000,false);
        try {
            WilabsClusterTestLauncher.<AbstractServer<TCPMessageSocket>>await(tcp::listen);
            WilabsClusterTestLauncher.<AbstractServer<HttpMessageSocket<com.approok.web.http.HttpRequest>>>await(http::listen);
            var built = new CompletableFuture<Void>();
            worker.document("invoice.pdf",doc).build(ready -> built.complete(null));
            built.get(5,SECONDS);
            for (String protocol : List.of("tcp","http","queue"))
                assertEquals(1,list("scope=local&protocol="+protocol).path("total").asInt(), protocol);
        } finally {
            worker.shutdownGracefully(0,1,SECONDS);
            tcp.stop();
            WilabsClusterTestLauncher.<Void>await(done -> http.stopGracefully().onComplete(done));
        }
    }

    private JsonNode awaitCount(String query,int count) throws Exception {
        long deadline = System.nanoTime()+SECONDS.toNanos(12);
        JsonNode result;
        do {
            result=list(query);
            if (result.path("total").asInt()==count && result.path("pendingNodes").isEmpty()) return result;
            Thread.sleep(100);
        } while (System.nanoTime()<deadline);
        fail(result.toString()); return result;
    }

    private static int port() throws Exception {
        try (var socket=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {return socket.getLocalPort();}
    }
    private JsonNode list(String query) throws Exception {
        var reply=get("/api/v1/channels?"+query);
        assertEquals(200,reply.statusCode(),reply.body());
        return JSON.readTree(reply.body());
    }
    private HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(4)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
