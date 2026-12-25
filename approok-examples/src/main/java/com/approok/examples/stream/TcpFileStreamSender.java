package com.approok.examples.stream;

import java.io.EOFException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;

import com.approok.core.Context;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.buffer.Buffer;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.examples.support.ExampleSupport;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.chain.FileChain;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.type.SendDataMode;

/** Sends a file chain to a separate AppRook stream receiver on loopback. */
public final class TcpFileStreamSender {

    static final String HOST = "127.0.0.1";
    static final int CHUNK_BYTES = 4_096;
    static final int INTERRUPTED = 2;
    static final String FINAL_ACK = "Sender received final ACK for ";
    static final String DISCONNECTED = "Sender disconnected before final ACK after ";

    private TcpFileStreamSender() {
    }

    /**
     * Sends one non-empty file with Base64-encoded links and waits for the final chain acknowledgement.
     * A premature disconnect after a data-link acknowledgement exits with status {@code 2}.
     *
     * @param args receiver port and source file path
     * @throws Exception if the source, connection, transfer or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            throw new IllegalArgumentException("Use TcpFileStreamSender <receiver-port> <source-file>");
        }
        int port = parsePort(args[0]);
        if (port < 1 || port > 65_535) {
            throw new IllegalArgumentException("Supply a receiver port between 1 and 65535");
        }
        Path source = Path.of(args[1]);
        if (!Files.isRegularFile(source)) {
            throw new IllegalArgumentException("Supply a regular source file");
        }

        var app = new EventBusApplication("tcp-file-stream-sender", ExampleSupport.runtimeConfig());
        int exitCode;
        try (AutoCloseable stop = () -> ExampleSupport.shutdown(app)) {
            ExampleSupport.deploy(app);
            exitCode = send(app, port, source);
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int parsePort(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new NumberFormatException("Supply a numeric TCP port");
        }
    }

    /** Sends a file over loopback from an already running AppRook context. */
    public static int send(Context app, int port, Path source) throws Exception {
        var output = OutputProvider.create(null, false);
        var chain = FileChain.create(app, source, output, CHUNK_BYTES);
        chain.setSendDataMode(SendDataMode.NEVER);
        // The source is already open. Use fixed wire metadata and let the receiver choose its path.
        chain.setFile("source.bin");
        chain.setFileName("source.bin");
        chain.setFileType("application/octet-stream");
        var network = new NetworkClientConfig().setConnectTimeout(3_000).setReconnectAttempts(0);
        network.setEventLoopGroupThreads(1);
        var target = new SocketOutputTarget(app, chain.getId(), SocketAddress.inetSocketAddress(port, HOST),
                network, false) {
            @Override
            public Future<Void> write(ChainLink link) {
                // Base64 excludes the TCP delimiter, even when the source chunk contains it.
                transformPayload(link, Base64.getEncoder()::encode);
                return super.write(link);
            }
        };
        output.addOutputTarget(target);

        var finished = new CompletableFuture<Long>();
        var intermediateAcks = new AtomicInteger();
        var lastLinkAcknowledged = new AtomicBoolean();
        try (AutoCloseable closeInput = () -> ExampleSupport.await(chain.getFileInputSource().close());
                AutoCloseable closeTarget = () -> {
                    if (target.getChannel() != null) {
                        ExampleSupport.await(Futures.join(target.close()));
                    }
                }) {
            // Attach the close observer before the chain starts writing links.
            ExampleSupport.await(output.initOutputs(chain.getId()));
            var socket = target.getChannel();
            output.onChainLinkTransferComplated(link -> {
                if (link.isChainComplated()) {
                    lastLinkAcknowledged.set(true);
                } else {
                    intermediateAcks.incrementAndGet();
                }
            });
            socket.closeFuture().addListener(closed -> {
                // The final reply closes the socket before invoking the chain completion callback.
                if (!lastLinkAcknowledged.get()) {
                    finished.completeExceptionally(new EOFException("Stream socket closed before final ACK"));
                }
            });
            target.onTransferException(finished::completeExceptionally);
            chain.onChainLinkTransferException(link -> finished.completeExceptionally(link.cause()));
            chain.onChainTransferComplated(link -> finished.complete(link.chainPosition()));
            chain.send();

            try {
                long bytes = finished.get(15, TimeUnit.SECONDS);
                if (bytes != chain.getChainSize()) {
                    throw new IllegalStateException("Final ACK did not cover the complete source file");
                }
                System.out.println(FINAL_ACK + bytes + " bytes");
                return 0;
            } catch (ExecutionException failure) {
                int count = intermediateAcks.get();
                if (failure.getCause() instanceof EOFException && count > 0) {
                    System.err.println(DISCONNECTED + count + " link ACKs");
                    return INTERRUPTED;
                }
                throw failure;
            }
        }
    }

    static void transformPayload(ChainLink link, UnaryOperator<byte[]> transform) {
        var original = link.getPayload();
        try {
            var replacement = Buffer.buffer(transform.apply(original.getBytes()));
            try {
                link.setPayload(replacement);
            } finally {
                replacement.release();
            }
        } finally {
            original.release();
        }
    }
}
