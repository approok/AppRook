package com.approok.stream.chain;

import static org.junit.jupiter.api.Assertions.*;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.channels.ClosedChannelException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.stream.provider.FileInputSource;
import com.approok.stream.provider.FileOutputTarget;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.OutputProviderImpl;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.socket.StreamServer;
import com.approok.stream.socket.StreamTransferException;
import com.approok.stream.type.SendDataMode;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SingleTargetTransferTest {

    @TempDir Path directory;

    @Test void localWritesAllPartsAndNotifiesAfterClosing() throws Exception {
        byte[] bytes = new byte[29_001];
        new java.util.Random(31).nextBytes(bytes);
        Path source = Files.write(directory.resolve("source"), bytes);
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 7);
        var target = new FileOutputTarget(directory.resolve("destination"), chain.getId(), false);
        provider.addOutputTarget(target);
        Outcome outcome = new Outcome(chain);

        chain.send();
        chain.send();

        assertNull(outcome.result().cause());
        assertEquals(bytes.length, outcome.result().chainPosition());
        assertEquals(0, outcome.failures.get());
        assertEquals(1, outcome.successes.get());
        assertFalse(chain.getFileInputSource().getChannel().isOpen());
        assertFalse(target.getChannel().isOpen());
        assertArrayEquals(bytes, Files.readAllBytes(target.getFile()));
    }

    @Test void completesEmptyFileWithZeroPosition() throws Exception {
        Path source = Files.createFile(directory.resolve("empty"));
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 4096);
        Path destination = Files.write(directory.resolve("destination"), new byte[3]);
        provider.addOutputTarget(new FileOutputTarget(destination, chain.getId(), false));
        Outcome outcome = new Outcome(chain);

        chain.send();

        assertNull(outcome.result().cause());
        assertEquals(0, outcome.result().chainPosition());
        assertEquals(0, Files.size(destination));
        assertFalse(chain.getFileInputSource().getChannel().isOpen());
    }

    @Test void closingFromTheLastLocalWriteObserverDoesNotCancelTheTransfer() throws Exception {
        Path source = Files.write(directory.resolve("source"), new byte[3]);
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 2);
        var target = new FileOutputTarget(directory.resolve("destination"), chain.getId(), false);
        provider.addOutputTarget(target);
        provider.onChainLinkTransferComplated(link -> {
            if (link.isChainComplated()) {
                link.getChainInfo().put("complated", false);
                Futures.join(target.close());
            }
        });
        Outcome outcome = new Outcome(chain);

        chain.send();

        assertNull(outcome.result().cause());
        assertEquals(1, outcome.successes.get());
        assertEquals(0, outcome.failures.get());
        assertFalse(target.getChannel().isOpen());
    }

    @Test void providerOwnsAnAsynchronousFileTargetCloseOverride() throws Exception {
        Path source = Files.write(directory.resolve("source"), new byte[]{1, 2, 3});
        var permitClose = Promise.<Void>promise();
        var closes = new AtomicInteger();
        var provider = new OutputProviderImpl(null, false) {
            @Override public Future<Void> close(ChainLink link) {
                return getOutputs().getFirst().close();
            }
        };
        FileChain chain = FileChain.create(null, source, provider, 8);
        Path destination = directory.resolve("target");
        var target = new FileOutputTarget(destination, chain.getId(), false) {
            @Override public Future<Void> close() {
                if (closes.incrementAndGet() > 1)
                    return Future.failedFuture(new IllegalStateException("target closed twice"));
                return Future.future(result -> permitClose.onSuccess(ignored ->
                        Futures.join(super.close()).onSuccess(closed -> result.tryComplete()).onFailure(result::tryFail)));
            }
        };
        provider.addOutputTarget(target);
        Outcome outcome = new Outcome(chain);

        try {
            chain.send();
            assertEquals(1, closes.get());
            assertFalse(outcome.result.isDone());
        } finally {
            permitClose.tryComplete();
        }

        assertNull(outcome.result().cause());
        assertEquals(1, outcome.successes.get());
        assertEquals(1, closes.get());
        assertFalse(target.getChannel().isOpen());
        assertEquals(-1, Files.mismatch(source, destination));
    }

    @Test void directFileTargetCanReopenAfterClosing() {
        var output = new FileOutputTarget(directory.resolve("reopened"), "chain", false);
        assertTrue(Futures.join(output.init()).succeeded());
        var first = output.getChannel();
        assertTrue(Futures.join(output.close()).succeeded());
        assertFalse(first.isOpen());

        assertTrue(Futures.join(output.init()).succeeded());
        var second = output.getChannel();
        assertNotSame(first, second);
        assertTrue(second.isOpen());
        assertTrue(Futures.join(output.close()).succeeded());
        assertFalse(second.isOpen());
    }

    @Test void initializationErrorBeforeFirstPartStillClosesTheSource() throws Exception {
        Path source = Files.write(directory.resolve("source"), new byte[3]);
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 2);
        provider.addOutputTarget(new FileOutputTarget(directory.resolve("missing/target"), chain.getId(), false));
        Outcome outcome = new Outcome(chain);

        chain.send();

        assertTrue(outcome.result().cause() instanceof IOException);
        assertEquals(chain.getId(), outcome.result().getChainId());
        assertEquals(0, outcome.result().chainPosition());
        assertEquals(1, outcome.failures.get());
        assertFalse(chain.getFileInputSource().getChannel().isOpen());
    }

    @Test void sourceErrorIsReportedInsteadOfLookingLikeEof() throws Exception {
        Path source = Files.write(directory.resolve("source"), new byte[3]);
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 2);
        var output = new FileOutputTarget(directory.resolve("target"), chain.getId(), false);
        provider.addOutputTarget(output);
        chain.getFileInputSource().getChannel().close();
        Outcome outcome = new Outcome(chain);

        chain.send();

        assertTrue(outcome.result().cause() instanceof ClosedChannelException);
        assertEquals(1, outcome.failures.get());
        assertFalse(output.getChannel().isOpen());
    }

    @Test void closeDuringInitializationCancelsAndWaitsForTheLateOpen() throws Exception {
        Path source = Files.write(directory.resolve("source"), new byte[3]);
        Path destination = directory.resolve("destination");
        OutputProvider provider = OutputProvider.create(null, false);
        FileChain chain = FileChain.create(null, source, provider, 2);
        var target = new FileOutputTarget(destination, chain.getId(), false) {
            final CompletableFuture<Promise<java.nio.channels.FileChannel>> opening = new CompletableFuture<>();
            @Override public Future<java.nio.channels.FileChannel> init() {
                return initializeOnce(opening::complete);
            }
            java.nio.channels.FileChannel open() throws IOException {
                outFile = new java.io.RandomAccessFile(destination.toFile(), "rw");
                return outFile.getChannel();
            }
        };
        provider.addOutputTarget(target);
        Outcome outcome = new Outcome(chain);
        chain.send();
        var open = await(target.opening);

        var closed = Futures.join(target.close());
        assertFalse(outcome.result.isDone());
        var openedChannel = target.open();
        open.complete(openedChannel);

        assertTrue(outcome.result().cause() instanceof CancellationException);
        assertTrue(closed.succeeded());
        assertFalse(openedChannel.isOpen());
        assertFalse(chain.getFileInputSource().getChannel().isOpen());
        assertEquals(1, outcome.failures.get());
    }

    @Test void emptyTcpTransferUsesOneFinalLinkAndCleansTheReceiverRecord() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[0], 5000);
            sender.chain.setData(new com.approok.core.json.JsonObject().put("kind", "empty"));
            sender.chain.send();
            ChainLink link = await(loopback.first);
            assertEquals(0, link.payloadLength());
            assertEquals(0, link.chainPosition());
            assertTrue(link.isChainComplated());
            assertEquals("empty", link.getChainInfo().getJsonObject("data").getString("kind"));
            assertTrue(loopback.server.getChains().containsKey(link.getChainId()));
            loopback.acknowledge(link);

            assertNull(sender.outcome.result().cause());
            assertEquals(1, sender.outcome.successes.get());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
            assertEquals(0, Files.size(loopback.received.getFile()));
            loopback.checkNoTransfers();
        }
    }

    @Test void disconnectFailsOnceAndClosesBothEnds() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[12], 5000);
            sender.chain.send();
            ChainLink link = await(loopback.first);
            link.getSocket().close().get(5, TimeUnit.SECONDS);

            assertTrue(sender.outcome.result().cause() instanceof EOFException);
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
            assertTrue(Futures.join(sender.target.close()).succeeded());
            loopback.checkNoTransfers();
            assertFalse(loopback.received.getChannel().isOpen());
        }
    }

    @Test void missingAckFailsAndClosesTheSocket() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[12], 500);
            sender.chain.send();
            await(loopback.first);

            assertTrue(sender.outcome.result().cause() instanceof CommTimeoutException);
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.target.getChannel().isOpen());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
        }
    }

    @Test void cancellationBeforeFinalAckWinsAndClosesTheInput() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[1], 5000);
            sender.chain.send();
            ChainLink link = await(loopback.first);
            Futures.join(sender.target.close());

            assertTrue(sender.outcome.result().cause() instanceof CancellationException);
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
            link.getSocket().closeFuture().get(5, TimeUnit.SECONDS);
            loopback.checkNoTransfers();
        }
    }

    @Test void finalAckWinsEvenIfAnAckObserverClosesTheTarget() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[1], 5000);
            sender.chain.getOutputProvider().onChainLinkTransferComplated(link -> Futures.join(sender.target.close()));
            sender.chain.onChainLinkTransferComplated(link -> { throw new IllegalStateException("observer"); });
            sender.chain.send();
            loopback.acknowledge(await(loopback.first));

            assertNull(sender.outcome.result().cause());
            assertEquals(1, sender.outcome.successes.get());
            assertEquals(0, sender.outcome.failures.get());
        }
    }

    @Test void finalAckClosesTheOriginalTargetEvenIfItsObserverRemovesIt() throws Exception {
        try (var loopback = new Loopback()) {
            var closed = new AtomicInteger();
            var closingStarted = new CompletableFuture<Void>();
            Promise<Void> providerCleanup = Promise.promise();
            var provider = new OutputProviderImpl(null, false) {
                @Override public Future<Void> close(ChainLink link) {
                    closed.incrementAndGet();
                    closingStarted.complete(null);
                    return providerCleanup;
                }
            };
            var sender = loopback.sender(new byte[3], 5000, provider);
            provider.onChainLinkTransferComplated(link -> {
                provider.removeOutputTarget(sender.target);
                sender.chain.setCurrentChainLink(null);
            });
            sender.chain.send();
            loopback.acknowledge(await(loopback.first));
            try {
                await(closingStarted);
                assertFalse(sender.outcome.result.isDone());
            } finally {
                providerCleanup.tryComplete();
            }

            assertNull(sender.outcome.result().cause());
            assertEquals(1, sender.outcome.successes.get());
            assertTrue(provider.getOutputs().isEmpty());
            assertEquals(1, closed.get());
            assertFalse(sender.target.getChannel().isOpen());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
        }
    }

    @Test void providerCanWaitForTheAcknowledgedSocketToClose() throws Exception {
        try (var loopback = new Loopback()) {
            var closed = new AtomicInteger();
            var provider = new OutputProviderImpl(null, false) {
                @Override public Future<Void> close(ChainLink link) {
                    closed.incrementAndGet();
                    Promise<Void> completion = Promise.promise();
                    link.getSocket().closeFuture().addListener(ignored -> completion.tryComplete());
                    return completion;
                }
            };
            var sender = loopback.sender(new byte[3], 5000, provider);
            sender.chain.send();
            loopback.acknowledge(await(loopback.first));

            assertNull(sender.outcome.result().cause());
            assertEquals(1, closed.get());
            assertFalse(sender.target.getChannel().isOpen());
            loopback.checkNoTransfers();
        }
    }

    @Test void providerCleanupFailureStillClosesTheAcknowledgedTarget() throws Exception {
        try (var loopback = new Loopback()) {
            var closed = new AtomicInteger();
            var cleanupFailure = new IOException("provider close failed");
            var provider = new OutputProviderImpl(null, false) {
                @Override public Future<Void> close(ChainLink link) {
                    closed.incrementAndGet();
                    return Future.failedFuture(cleanupFailure);
                }
            };
            var sender = loopback.sender(new byte[3], 5000, provider);
            sender.chain.send();
            loopback.acknowledge(await(loopback.first));

            var cause = (StreamTransferException) sender.outcome.result().cause();
            assertSame(cleanupFailure, cause.getCause());
            assertEquals(3, cause.transferred());
            assertEquals(1, closed.get());
            assertFalse(sender.target.getChannel().isOpen());
        }
    }

    @Test void localCloseFailurePreservesTheAlreadyConfirmedRemoteDelivery() throws Exception {
        try (var loopback = new Loopback()) {
            var closes = new AtomicInteger();
            var provider = OutputProvider.create(null, false);
            var chain = new FileChain(loopback.context, provider) {
                @Override public void close() {
                    closes.incrementAndGet();
                    super.close();
                }
            };
            Path path = Files.write(directory.resolve("source"), new byte[3]);
            chain.setId("custom-source");
            chain.setChainSize(3);
            chain.setBufferSize(4);
            chain.setFile(path.toString());
            chain.setFileName(path.getFileName().toString());
            chain.setFileInputStreamProvider(FileInputSource.from(chain));
            var sender = loopback.sender(chain, 5000);
            provider.onChainLinkTransferComplated(link -> {
                link.getChainInfo().put("position", 1L);
                link.getChainInfo().put("chainSize", 17L);
                link.getChainInfo().put("id", "observer-modified");
            });
            var source = sender.chain.getFileInputSource();
            source.close();
            IOException closeFailure = new IOException("local close failed");
            sender.chain.setFileInputStreamProvider(new FileInputSource(source.getFile(), false) {
                @Override public Promise<Void> close() {
                    super.close();
                    Promise<Void> result = Promise.promise();
                    result.fail(closeFailure);
                    return result;
                }
            });
            sender.chain.send();
            loopback.acknowledge(await(loopback.first));

            var cause = (StreamTransferException) sender.outcome.result().cause();
            assertEquals(3, cause.transferred());
            assertEquals(3, cause.size());
            assertEquals(1, closes.get());
            assertSame(sender.target, cause.getOutputTarget());
            assertSame(closeFailure, cause.getCause());
            assertEquals(0, sender.outcome.successes.get());
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.target.getChannel().isOpen());
        }
    }

    @Test void remoteRejectionPreservesTheCauseAndCleansTheReceiverRecord() throws Exception {
        try (var loopback = new Loopback()) {
            loopback.server.onNewChainTransferRequest(request ->
                    request.onComplate().handle(Future.failedFuture(new IOException("receiver rejected stream"))));
            var sender = loopback.sender(new byte[1], 5000);
            sender.chain.send();

            assertTrue(sender.outcome.result().cause() instanceof IOException);
            assertEquals("receiver rejected stream", sender.outcome.result().cause().getMessage());
            assertEquals(1, sender.outcome.failures.get());
            loopback.checkNoTransfers();
        }
    }

    @Test void oversizedSecondFrameClosesTheReceiverAndReleasesTheTransfer() throws Exception {
        try (var loopback = new Loopback(server -> server.setMaxFrameBytes(2048))) {
            var rejection = new CompletableFuture<Throwable>();
            loopback.server.onExceptionCaught(rejection::complete);
            var sender = loopback.sender(new byte[8], 5000);
            sender.chain.setSendDataMode(SendDataMode.LAST_PART);
            sender.chain.setData(new JsonObject().put("data", "x".repeat(4096)));
            sender.chain.send();
            ChainLink first = await(loopback.first);
            loopback.server.setMaxFrameBytes(4 * 1024 * 1024);
            first.nextChainLink();

            assertTrue(await(rejection) instanceof TooLongFrameException);
            assertTrue(sender.outcome.result().cause() instanceof EOFException);
            assertEquals(0, sender.outcome.successes.get());
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
            first.getSocket().closeFuture().get(5, TimeUnit.SECONDS);
            loopback.checkNoTransfers();
            assertFalse(loopback.received.getChannel().isOpen());
            assertEquals(1, loopback.receivedLinks.get());
            assertEquals(4, Files.size(loopback.received.getFile()));
        }
    }

    @Test void clientLimitRejectsAnOversizedReplyAndIsCapturedAtConnect() throws Exception {
        try (var loopback = new Loopback()) {
            var sender = loopback.sender(new byte[1], 5000);
            assertEquals(4 * 1024 * 1024, loopback.server.getMaxFrameBytes());
            assertEquals(4 * 1024 * 1024, sender.target.getMaxFrameBytes());
            assertThrows(IllegalArgumentException.class, () -> sender.target.setMaxFrameBytes(0));
            sender.target.setMaxFrameBytes(2048);
            sender.chain.setData(new JsonObject().put("data", "x".repeat(4096)));
            var connected = new CompletableFuture<Void>();
            sender.chain.getOutputProvider().initOutputs(sender.chain.getId()).onSuccess(connected::complete)
                    .onFailure(connected::completeExceptionally);
            await(connected);
            var rejection = new CompletableFuture<Throwable>();
            ((ChainLinkSocket) sender.target.getChannel()).onExceptionCaught(rejection::complete);
            sender.target.setMaxFrameBytes(4 * 1024 * 1024);

            sender.chain.send();
            loopback.acknowledge(await(loopback.first));

            assertTrue(await(rejection) instanceof TooLongFrameException);
            assertTrue(sender.outcome.result().cause() instanceof EOFException);
            assertEquals(0, sender.outcome.successes.get());
            assertEquals(1, sender.outcome.failures.get());
            assertFalse(sender.target.getChannel().isOpen());
            assertFalse(sender.chain.getFileInputSource().getChannel().isOpen());
            loopback.checkNoTransfers();
        }
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(8, TimeUnit.SECONDS);
    }

    private static final class Outcome {
        final CompletableFuture<ChainLink> result = new CompletableFuture<>();
        final AtomicInteger successes = new AtomicInteger();
        final AtomicInteger failures = new AtomicInteger();

        Outcome(Chain chain) {
            chain.onChainTransferComplated(link -> {
                successes.incrementAndGet();
                result.complete(link);
            });
            chain.onChainLinkTransferException(link -> {
                failures.incrementAndGet();
                result.complete(link);
            });
        }

        ChainLink result() throws Exception {
            return await(result);
        }
    }

    private record Sender(FileChain chain, SocketOutputTarget target, Outcome outcome) {}

    private final class Loopback implements AutoCloseable {
        private final Context context;
        private final Listener server;
        private final CompletableFuture<ChainLink> first = new CompletableFuture<>();
        private final AtomicInteger receivedLinks = new AtomicInteger();
        private FileOutputTarget received;

        Loopback() throws Exception {
            this(server -> {});
        }

        Loopback(Consumer<StreamServer> configure) throws Exception {
            var config = new AppRookConfig();
            config.setContextThreadCount(1);
            config.setWorkerThreadCount(1);
            context = new Context(config) {};
            server = new Listener(context);
            configure.accept(server);
            server.onNewChainTransferRequest(request -> {
                var chain = request.getChain();
                received = new FileOutputTarget(directory.resolve("received"), chain.getId(), false);
                OutputProvider output = OutputProvider.create(null, false, received);
                chain.setOutputProvider(output);
                output.initOutputs(chain.getId()).onComplete(request.onComplate());
            });
            server.addChainLinkReceivedListener((link, output) -> {
                receivedLinks.incrementAndGet();
                output.write(link).onSuccess(first::complete).onFailure(first::completeExceptionally);
            });
            var listening = new CompletableFuture<Void>();
            server.listen(result -> {
                if (result.succeeded()) listening.complete(null);
                else listening.completeExceptionally(result.cause());
            });
            await(listening);
        }

        Sender sender(byte[] content, int timeout) throws Exception {
            return sender(content, timeout, OutputProvider.create(null, false));
        }

        Sender sender(byte[] content, int timeout, OutputProvider provider) throws Exception {
            Path source = Files.write(directory.resolve("source"), content);
            return sender(FileChain.create(context, source, provider, 4), timeout);
        }

        Sender sender(FileChain chain, int timeout) {
            var config = new NetworkClientConfig();
            config.setEventLoopGroupThreads(1);
            config.setSocketTimeout(timeout);
            var target = new SocketOutputTarget(context, chain.getId(),
                    SocketAddress.inetSocketAddress(server.port(), "127.0.0.1"), config, false);
            chain.getOutputProvider().addOutputTarget(target);
            return new Sender(chain, target, new Outcome(chain));
        }

        void acknowledge(ChainLink link) throws Exception {
            assertTrue(Futures.join(received.close()).succeeded());
            link.coplateChainTransfer().get(5, TimeUnit.SECONDS);
        }

        void checkNoTransfers() throws Exception {
            server.getWorkerGroup().next().submit(() -> assertTrue(server.getChains().isEmpty())).get(5, TimeUnit.SECONDS);
        }

        @Override public void close() throws Exception {
            try {
                server.shutdown();
            } finally {
                context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
                context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
            }
        }
    }

    private static final class Listener extends StreamServer {
        private Channel bound;
        Listener(Context context) {
            super(context, endpoint());
        }
        private static TCPServerConfig endpoint() {
            var config = new TCPServerConfig();
            config.setHost("127.0.0.1").setPort(0);
            config.setWorkerThreads(1);
            return config;
        }
        @Override protected Future<Channel> doBind(ServerBootstrap bootstrap) {
            return super.doBind(bootstrap).onSuccess(channel -> bound = channel);
        }
        int port() {
            return ((InetSocketAddress) bound.localAddress()).getPort();
        }
        void shutdown() throws Exception {
            bound.close().get(5, TimeUnit.SECONDS);
            getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
            mBossGroup.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
    }
}
