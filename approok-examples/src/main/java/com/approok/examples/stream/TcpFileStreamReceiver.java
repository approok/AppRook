package com.approok.examples.stream;

import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.examples.support.ExampleSupport;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.chain.NewChainTransferRequest;
import com.approok.stream.provider.FileOutputTarget;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.socket.StreamServer;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;

/** Receives one file into a staging path and acknowledges delivery after promoting it. */
public final class TcpFileStreamReceiver {

    static final String READY = "Receiver listening on port ";
    static final String DELIVERED = "Receiver delivered ";
    static final String INTERRUPTED = "Receiver interrupted after ";

    private TcpFileStreamReceiver() {
    }

    /**
     * Runs a one-transfer receiver and decodes each Base64-encoded link before writing it.
     * In interruption mode it closes the connection after
     * writing the second non-final link and discards the staged file.
     *
     * @param args port (zero to select a free port), destination, and optional {@code --interrupt} and {@code --paced}
     * @throws Exception if the listener, transfer or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException("Use TcpFileStreamReceiver <port-or-0> <destination> [--interrupt] [--paced]");
        }
        var options = Arrays.asList(args).subList(2, args.length);
        if (options.stream().anyMatch(option -> !option.equals("--interrupt") && !option.equals("--paced"))
                || options.stream().distinct().count() != options.size()) throw new IllegalArgumentException("Invalid receiver options");
        int port = TcpFileStreamSender.parsePort(args[0]);
        if (port < 0 || port > 65_535) {
            throw new IllegalArgumentException("Supply a port between 0 and 65535");
        }
        Path destination = Path.of(args[1]).toAbsolutePath();
        if (Files.exists(destination)) {
            throw new IOException("Destination already exists. Choose a new destination");
        }
        boolean interrupt = options.contains("--interrupt");
        var app = new EventBusApplication("tcp-file-stream-receiver", ExampleSupport.runtimeConfig());
        long bytes;
        try (AutoCloseable stopApp = () -> ExampleSupport.shutdown(app);
                var transfer = new IncomingFile(destination, interrupt, options.contains("--paced"))) {
            ExampleSupport.deploy(app);
            var server = new ListeningServer(app, port);
            try (server) {
                server.onExceptionCaught(transfer.finished::completeExceptionally);
                server.onNewChainTransferRequest(transfer::prepare);
                server.addChainLinkReceivedListener(transfer::accept);
                ExampleSupport.<AbstractServer<ChainLinkSocket>>await(server::listen);
                System.out.println(READY + server.port());
                System.out.flush();
                bytes = transfer.finished.get(30, TimeUnit.SECONDS);
            }
        }
        if (interrupt) {
            System.out.println(INTERRUPTED + bytes + " bytes; staging file removed");
        } else {
            System.out.println(DELIVERED + bytes + " bytes; final ACK sent");
        }
    }

    private static final class IncomingFile implements AutoCloseable {
        private final Path destination;
        private final Path staging;
        private final boolean interrupt;
        private final boolean paced;
        private final CompletableFuture<Long> finished = new CompletableFuture<>();
        // The listener uses one worker, so these fields are updated by one event loop.
        private FileOutputTarget file;
        private int links;
        private boolean closing;

        private IncomingFile(Path destination, boolean interrupt, boolean paced) throws IOException {
            this.destination = destination;
            this.interrupt = interrupt;
            this.paced = paced;
            try {
                staging = Files.createTempFile(destination.getParent(), "approok-stream-", ".part");
            } catch (NoSuchFileException missing) {
                throw new NoSuchFileException(null, null, "Destination directory not found");
            }
        }

        private void prepare(NewChainTransferRequest request) {
            if (file != null) {
                request.onComplate().handle(Future.failedFuture("This receiver handles one transfer"));
                return;
            }
            if (interrupt && request.getChain().getChainSize() <= 2L * TcpFileStreamSender.CHUNK_BYTES) {
                var failure = new IOException("Interruption mode requires more than two full chunks");
                finished.completeExceptionally(failure);
                request.onComplate().handle(Future.failedFuture(failure));
                return;
            }
            var output = OutputProvider.create(null, false);
            file = new FileOutputTarget(staging, request.getChain().getId(), false);
            request.getChain().setOutputProvider(output.addOutputTarget(file));
            request.getChainLink().getSocket().closeFuture().addListener(closed -> {
                if (!closing) {
                    finished.completeExceptionally(new EOFException("Sender disconnected during the transfer"));
                }
            });
            output.initOutputs(request.getChain().getId()).onComplete(result -> {
                request.onComplate().handle(result);
                if (result.failed()) {
                    finished.completeExceptionally(result.cause());
                }
            });
        }

        private void accept(ChainLink link, OutputProvider output) {
            try {
                TcpFileStreamSender.transformPayload(link, Base64.getDecoder()::decode);
            } catch (IllegalArgumentException failure) {
                finished.completeExceptionally(new IOException("Invalid Base64 stream payload", failure));
                return;
            }
            output.write(link).onSuccess(written -> {
                if (paced) {
                    var socket = written.getSocket();
                    socket.getContext().timer(ignored -> acknowledge(written), socket.eventLoop(), 900);
                } else acknowledge(written);
            }).onFailure(finished::completeExceptionally);
        }

        private void acknowledge(ChainLink link) {
            try {
                long bytes = file.getChannel().position();
                if (bytes != link.chainPosition()) {
                    throw new IOException("Stream position differs from the bytes written");
                }
                links++;
                if (interrupt && links == 2 && !link.isChainComplated()) {
                    closing = true;
                    link.getSocket().close().addListener(closed -> {
                        if (closed.isSuccess()) finished.complete(bytes);
                        else finished.completeExceptionally(closed.cause());
                    });
                } else if (link.isChainComplated()) {
                    if (interrupt || bytes != link.getChainSize()) {
                        throw new IOException("Unexpected final link or incomplete received file");
                    }
                    closing = true;
                    // Commit the complete file before sending the final protocol acknowledgement.
                    Futures.join(file.close()).onSuccess(ignored -> deliver(link, bytes))
                            .onFailure(finished::completeExceptionally);
                } else {
                    link.nextChainLink();
                }
            } catch (IOException failure) {
                finished.completeExceptionally(failure);
            }
        }

        private void deliver(ChainLink link, long bytes) {
            try {
                Files.move(staging, destination);
                link.coplateChainTransfer().addListener(sent -> {
                    if (sent.isSuccess()) finished.complete(bytes);
                    else finished.completeExceptionally(sent.cause());
                });
            } catch (IOException failure) {
                finished.completeExceptionally(failure);
            }
        }

        @Override
        public void close() throws Exception {
            try {
                if (file != null && file.getChannel() != null && file.getChannel().isOpen()) {
                    ExampleSupport.await(Futures.join(file.close()));
                }
            } finally {
                Files.deleteIfExists(staging);
            }
        }
    }

    /** Captures the bound address so port zero works without reserving a port in the launcher. */
    private static final class ListeningServer extends StreamServer implements AutoCloseable {
        private Channel listener;

        private ListeningServer(EventBusApplication app, int port) {
            super(app, endpoint(port));
        }

        private static TCPServerConfig endpoint(int port) {
            var config = new TCPServerConfig();
            config.setHost(TcpFileStreamSender.HOST).setPort(port);
            config.setWorkerThreads(1);
            return config;
        }

        @Override
        protected Future<Channel> doBind(ServerBootstrap bootstrap) {
            return super.doBind(bootstrap).onSuccess(channel -> listener = channel);
        }

        // The server's lifecycle messages include this object's string representation.
        @Override
        public String toString() {
            return "[ loopback, SSL/TLS=" + getConfig().isSsl() + "]";
        }

        private int port() {
            return ((InetSocketAddress) listener.localAddress()).getPort();
        }

        @Override
        public void close() throws Exception {
            try {
                if (listener != null) {
                    listener.close().get(5, TimeUnit.SECONDS);
                }
            } finally {
                stop();
                getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
                mBossGroup.terminationFuture().get(10, TimeUnit.SECONDS);
            }
        }
    }
}
