package com.approok.examples.management;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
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

/** Starts application TCP listeners and verifies their framed request-reply exchanges. */
final class DemoTcp {

    private static final String SAMPLE = "synthetic request";

    private DemoTcp() {
    }

    /** Starts a listener registered in the owning service's TCP diagnostics. */
    static AutoCloseable listen(Context context, int port) throws Exception {
        var config = new TCPServerConfig().setHost(DemoNode.HOST).setPort(port);
        config.setWorkerThreads(1);
        var server = new TCPServer(context, config);
        server.onClientConnected(socket -> socket.handler(request -> {
            Buffer body = Buffer.buffer(context.getName() + ": " + text(request));
            try {
                request.replySuccess(body).addListener(written -> {
                    if (!written.isSuccess()) {
                        socket.close();
                    }
                });
            } finally {
                body.release();
            }
        }));
        try {
            ExampleSupport.<AbstractServer<TCPMessageSocket>>await(server::listen);
        } catch (Exception failure) {
            server.stop();
            throw failure;
        }
        return () -> {
            server.stop();
            server.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
        };
    }

    /** Opens a new connection, verifies its reply, and closes it so Management can observe connection churn. */
    static void exchange(Context context, DemoNode.Role role, int basePort) throws Exception {
        var config = new NetworkClientConfig().setConnectTimeout(1_500);
        var client = new TCPClient(context, config, context.getWorkerEventLoopGroup());
        try {
            var socket = ExampleSupport.await(client.connect(DemoNode.HOST, role.tcpPort(basePort)));
            var received = Promise.<AbstractInteractMessage>promise();
            socket.handler(received::tryComplete);
            socket.closeFuture().addListener(closed -> received.tryFail("TCP connection closed before the reply"));

            var body = Buffer.buffer(SAMPLE);
            TCPMessage request;
            try {
                request = new TCPMessage(body);
            } finally {
                body.release();
            }
            socket.writeAndFlush(request).addListener(written -> {
                if (!written.isSuccess()) {
                    received.tryFail(written.cause());
                }
            });

            var reply = ExampleSupport.await(received.future());
            if (!reply.succeeded() || !request.getId().equals(reply.getId())
                    || !(role.nodeName() + ": " + SAMPLE).equals(text(reply))) {
                throw new IOException("Unexpected TCP reply from " + role.nodeName(), reply.cause());
            }
        } finally {
            client.close();
        }
    }

    private static String text(AbstractInteractMessage message) {
        Buffer payload = message.getPayload();
        try {
            return payload.toString();
        } finally {
            payload.release();
        }
    }
}
