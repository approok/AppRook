package com.approok.examples.tcp;

import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.examples.support.ExampleSupport;

/** Exchanges a framed AppRook TCP message and its reply over a loopback connection. */
public final class TcpExample {
    private static final String CONFIG = "/examples/tcp/tcp.json";
    private static final String HOST = "127.0.0.1";
    private static final String REPLY_PREFIX = "Echo: ";

    private TcpExample() {
    }

    /**
     * Starts a TCP server, sends a UTF-8 message with a TCP client, and verifies the
     * reply status, message ID, and echoed text before closing the connection and server.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if startup, the message exchange, or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        int configuredPort = settings.getInteger("port", 0);
        String message = settings.getString("message");
        if (configuredPort < 0 || configuredPort > 65535 || message == null) {
            throw new IllegalArgumentException("Set a port between 0 and 65535 and supply a message string");
        }

        var app = new EventBusApplication("tcp-example", ExampleSupport.appRookConfig());
        try (AutoCloseable shutdown = () -> ExampleSupport.shutdown(app)) {
            ExampleSupport.deploy(app);

            var config = new TCPServerConfig().setHost(HOST).setPort(configuredPort);
            config.setWorkerThreads(1);
            var server = new TCPServer(app, config);
            server.onClientConnected(socket -> socket.handler(request -> echo(socket, request)));
            try (AutoCloseable stop = () -> stop(server)) {
                ExampleSupport.<AbstractServer<TCPMessageSocket>>await(server::listen);

                // This runtime owns one TCP listener. Its diagnostic sample reports the bound port.
                var listener = app.tcpServerDiagnostics().sample(app.id(), null).listeners().getFirst();
                int port = listener.boundAddress().port();
                System.out.printf("TCP server listening on %s:%d%n", HOST, port);

                var clientConfig = new NetworkClientConfig().setConnectTimeout(3_000);
                var client = new TCPClient(app, clientConfig, app.getWorkerEventLoopGroup());
                try {
                    var socket = ExampleSupport.await(client.connect(HOST, port));
                    exchange(socket, message);
                } finally {
                    client.close();
                }
            }
        }
        System.out.println("TCP request and reply verified");
    }

    private static void echo(TCPMessageSocket socket, AbstractInteractMessage request) {
        String message = text(request);
        System.out.println("TCP server received = " + message);
        Buffer reply = Buffer.buffer(REPLY_PREFIX + message);
        try {
            request.replySuccess(reply).addListener(written -> {
                if (!written.isSuccess()) {
                    socket.close();
                }
            });
        } finally {
            reply.release();
        }
    }

    private static void exchange(TCPMessageSocket socket, String message) throws Exception {
        TCPMessage request;
        Buffer body = Buffer.buffer(message);
        try {
            request = new TCPMessage(body);
        } finally {
            body.release();
        }

        Promise<AbstractInteractMessage> received = Promise.promise();
        socket.handler(received::tryComplete);
        socket.closeFuture().addListener(closed -> received.tryFail("TCP connection closed before the reply"));
        socket.writeAndFlush(request).addListener(written -> {
            if (!written.isSuccess()) {
                received.tryFail(written.cause());
            }
        });

        var reply = ExampleSupport.await(received.future());
        if (!reply.succeeded() || !request.getId().equals(reply.getId())) {
            throw new IllegalStateException("Expected a successful reply with the original request ID", reply.cause());
        }
        String response = text(reply);
        if (!(REPLY_PREFIX + message).equals(response)) {
            throw new IllegalStateException("The TCP reply did not echo the request text");
        }
        System.out.println("TCP client received = " + response);
    }

    private static String text(AbstractInteractMessage message) {
        Buffer payload = message.getPayload();
        try {
            return payload.toString();
        } finally {
            payload.release();
        }
    }

    private static void stop(TCPServer server) throws Exception {
        server.stop();
        server.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
    }
}
