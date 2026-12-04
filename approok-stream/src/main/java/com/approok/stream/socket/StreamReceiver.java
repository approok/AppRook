package com.approok.stream.socket;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.async.Futures;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.stream.chain.BufferChain;
import com.approok.stream.chain.Chain;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.chain.FileChain;
import com.approok.stream.chain.NewChainTransferRequest;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.OutputTarget;

import io.netty.channel.ChannelFuture;

/** Keeps a connection's received chains until the final reply or connection teardown. */
final class StreamReceiver {

    private final StreamServer server;
    private final ChainLinkSocket socket;
    private final Map<String, Incoming> transfers = new ConcurrentHashMap<>();

    StreamReceiver(StreamServer server, ChainLinkSocket socket) {
        this.server = server;
        this.socket = socket;
    }

    void receive(ChainLink link) {
        Incoming existing = transfers.get(link.getChainId());
        if (existing != null) {
            dispatch(existing, link);
            return;
        }
        try {
            Chain chain = switch (link.getChainType()) {
            case BUFFER -> BufferChain.fromJson(link.getChainInfo());
            case FILE -> FileChain.fromJson(link.getChainInfo());
            default -> throw new IllegalArgumentException("Unsupported stream source");
            };
            chain.setContext(server.getContext());
            Incoming incoming = new Incoming(chain);
            Map<String, Chain> chains = server.getChains();
            synchronized (chains) {
                if (chains.putIfAbsent(link.getChainId(), chain) != null)
                    throw new IllegalStateException("Stream chain ID already in use");
            }
            transfers.put(link.getChainId(), incoming);
            prepare(incoming, link);
        } catch (Exception cause) {
            link.sendTransferException(cause);
        }
    }

    private void prepare(Incoming incoming, ChainLink link) {
        try {
            var accept = server.onNewChainTransferRequest();
            if (accept == null) throw new IllegalStateException("No handler for incoming stream");
            accept.handle(NewChainTransferRequest.create(incoming.chain, link, result ->
                onEventLoop(() -> {
                    if (transfers.get(link.getChainId()) != incoming) {
                        incoming.closeOutputs();
                    } else if (result.succeeded()) {
                        dispatch(incoming, link);
                    } else {
                        fail(incoming, link, result.cause());
                    }
                }, incoming::closeOutputs)));
        } catch (Exception cause) {
            fail(incoming, link, cause);
        }
    }

    private void dispatch(Incoming incoming, ChainLink link) {
        try {
            if (incoming.finalLinkReceived) return;
            incoming.finalLinkReceived = Boolean.TRUE.equals(link.isChainComplated());
            if (server.chainLinkReceivedListeners() == null)
                throw new IllegalStateException("No handler for stream data");
            server.invokeChainLinkReceived(link, incoming.chain.getOutputProvider());
            if (incoming.finalLinkReceived && incoming.chain.onChainTransferComplated() != null)
                incoming.chain.onChainTransferComplated().handle(link);
        } catch (Exception cause) {
            fail(incoming, link, cause);
        }
    }

    void finalReply(AbstractInteractMessage reply, ChannelFuture write) {
        Buffer payload = reply.getPayload();
        if (payload == null) return;
        try {
            String id = payload.toJsonObject().getString("id");
            if (id == null) return;
            Incoming incoming = transfers.get(id);
            if (incoming != null) {
                write.addListener(result -> {
                    if (remove(id, incoming) && !result.isSuccess()) incoming.closeOutputs();
                });
            }
        } finally {
            payload.release();
        }
    }

    void close() {
        for (String id : transfers.keySet().toArray(String[]::new)) {
            Incoming incoming = transfers.get(id);
            if (incoming != null && remove(id, incoming)) incoming.closeOutputs();
        }
    }

    private void fail(Incoming incoming, ChainLink link, Throwable cause) {
        if (!remove(link.getChainId(), incoming)) return;
        try {
            link.sendTransferException(cause);
        } finally {
            incoming.closeOutputs();
        }
    }

    private boolean remove(String id, Incoming incoming) {
        if (!transfers.remove(id, incoming)) return false;
        Map<String, Chain> chains = server.getChains();
        synchronized (chains) {
            chains.remove(id, incoming.chain);
        }
        return true;
    }

    private void onEventLoop(Runnable action, Runnable afterShutdown) {
        if (socket.eventLoop().inEventLoop()) {
            action.run();
        } else {
            try {
                socket.eventLoop().execute(action);
            } catch (RejectedExecutionException closed) {
                afterShutdown.run();
            }
        }
    }

    private static final class Incoming {
        final Chain chain;
        boolean finalLinkReceived;
        final Set<OutputTarget<?>> closingTargets = Collections.newSetFromMap(new IdentityHashMap<>());

        Incoming(Chain chain) {
            this.chain = chain;
        }

        void closeOutputs() {
            OutputProvider provider = chain.getOutputProvider();
            if (provider == null || provider.getOutputs() == null) return;
            for (OutputTarget<?> target : provider.getOutputs()) {
                if (!chain.getId().equals(target.getChainId())) continue;
                synchronized (closingTargets) {
                    if (!closingTargets.add(target)) continue;
                }
                try {
                    Futures.join(target.close()).onFailure(Incoming::logCloseError);
                } catch (Exception error) {
                    logCloseError(error);
                }
            }
        }

        private static void logCloseError(Throwable error) {
            System.getLogger(StreamReceiver.class.getName()).log(System.Logger.Level.ERROR,
                    "Unable to close an incoming stream target", error);
        }
    }
}
