package com.approok.stream.chain;

import java.io.EOFException;
import java.util.function.Supplier;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.TCPMessage;
import com.approok.stream.provider.AbstractOutputProvider;
import com.approok.stream.provider.AbstractOutputTarget;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.OutputTarget;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.socket.ChainLinkSocket;
import com.approok.stream.socket.StreamTransferException;
import com.approok.stream.type.OutputTargetStatus;
import com.approok.stream.type.StreamTCPMessageCode;

/** Owns the outcome and cleanup of one send with at most one matching destination. */
final class SingleTargetTransfer {

    private enum Phase { ACTIVE, FINAL_ACCEPTED, CLOSING, DONE }

    private final AbstractChain chain;
    private final OutputProvider provider;
    private final OutputTarget<?> target;
    private final long expectedSize;
    private Phase phase = Phase.ACTIVE;
    private ChainLink currentLink;
    private boolean currentLinkIsFinal;
    private long acknowledgedPosition;

    SingleTargetTransfer(AbstractChain chain, OutputProvider provider, OutputTarget<?> target) {
        this.chain = chain;
        this.provider = provider;
        this.target = target;
        this.expectedSize = chain.getChainSize();
    }

    void observeTarget() {
        if (target instanceof AbstractOutputTarget<?> output) output.observeTransfer(this::fail, this::localWrite);
    }

    private synchronized void localWrite(ChainLink link) {
        if (phase == Phase.ACTIVE && currentLink == link && currentLinkIsFinal) phase = Phase.FINAL_ACCEPTED;
    }

    void start() {
        if (!isActive()) return;
        if (target == null) {
            fail(new IllegalStateException("No output target for stream " + chain.getId()));
            return;
        }
        try {
            provider.initOutputs(chain.getId()).onComplete(initialized -> {
                if (!isActive()) return;
                if (initialized.failed()) {
                    fail(initialized.cause());
                } else if (target.getStatus() != OutputTargetStatus.READY) {
                    fail(new IllegalStateException("Stream output target is not ready"));
                } else if (target instanceof SocketOutputTarget socket
                        && (socket.getChannel() == null || socket.getChannel().closeFuture().isDone())) {
                    fail(new EOFException("Stream socket closed during initialization"));
                } else {
                    if (target instanceof SocketOutputTarget socket) ((ChainLinkSocket) socket.getChannel()).setChain(chain);
                    sendNext();
                }
            });
        } catch (Exception error) {
            fail(error);
        }
    }

    private synchronized boolean isActive() {
        return phase == Phase.ACTIVE;
    }

    private synchronized ChainLink currentLink() {
        return currentLink;
    }

    synchronized boolean acknowledge(ChainLink link, boolean finalAck, long position) {
        if (phase != Phase.ACTIVE || currentLink != link || currentLinkIsFinal != finalAck) return false;
        if (finalAck) {
            if (position != expectedSize) return false;
            acknowledgedPosition = position;
            phase = Phase.FINAL_ACCEPTED;
        }
        return true;
    }

    void reply(TCPMessage reply) {
        ChainLink link = currentLink();
        switch (reply.getCode()) {
        case StreamTCPMessageCode.STREAM_CHAIN_LINK_TRANSFER_COMPLATE:
            if (!isActive()) return;
            link.setSocket(reply.getSocket());
            notify(chain.onChainLinkTransferComplated(), link);
            sendNext();
            break;
        case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_COMPLATE:
            if (!moveToClosing(Phase.FINAL_ACCEPTED)) return;
            link.setSocket(reply.getSocket());
            closeResources(link, null, true);
            break;
        case StreamTCPMessageCode.STREAM_CHAIN_TRANSFER_EXCEPTION:
            Throwable cause = reply.cause();
            fail(cause == null ? new IllegalStateException("Remote stream failed") : cause);
            break;
        default:
            break;
        }
    }

    private void sendNext() {
        try {
            while (isActive()) {
                ChainLink link = chain.readForTransfer();
                if (link == null) link = emptyLink();
                boolean finalLink = Boolean.TRUE.equals(link.isChainComplated());
                if (link.chainPosition() > expectedSize || (finalLink && link.chainPosition() != expectedSize))
                    throw new EOFException("Stream source length changed during transfer");
                synchronized (this) {
                    if (phase != Phase.ACTIVE) return;
                    currentLink = link;
                    currentLinkIsFinal = finalLink;
                    chain.setCurrentChainLink(link);
                }
                Future<ChainLink> write = provider.write(link);
                if (target instanceof SocketOutputTarget) {
                    write.onFailure(this::fail);
                    return;
                }
                if (!write.isComplated()) {
                    ChainLink submitted = link;
                    write.onComplete(result -> {
                        if (handleLocalWrite(submitted, finalLink, result)) sendNext();
                    });
                    return;
                }
                if (!handleLocalWrite(link, finalLink, write)) return;
            }
        } catch (Exception error) {
            fail(error);
        }
    }

    private ChainLink emptyLink() throws EOFException {
        if (currentLink() != null || expectedSize != 0)
            throw new EOFException("Stream source ended before its declared length");
        chain.setComplated(true);
        Buffer empty = Buffer.buffer();
        try {
            return chain.createLink(empty);
        } finally {
            empty.release();
        }
    }

    private boolean handleLocalWrite(ChainLink link, boolean finalLink, AsyncResult<ChainLink> result) {
        if (result.failed()) {
            if (moveToClosing(Phase.FINAL_ACCEPTED)) closeResources(link, result.cause(), false);
            else fail(result.cause());
            return false;
        }
        if (finalLink) {
            if (moveToClosing(Phase.FINAL_ACCEPTED) || moveToClosing(Phase.ACTIVE))
                closeResources(link, null, false);
            return false;
        }
        if (!isActive()) return false;
        notify(chain.onChainLinkTransferComplated(), link);
        return true;
    }

    private synchronized boolean moveToClosing(Phase expected) {
        if (phase != expected) return false;
        phase = Phase.CLOSING;
        return true;
    }

    private void fail(Throwable cause) {
        if (moveToClosing(Phase.ACTIVE)) closeResources(currentLink(), cause, false);
    }

    private void closeResources(ChainLink link, Throwable cause, boolean receiverAcknowledged) {
        Future<Void> input = close(chain::closeTransferInput);
        ChainLink terminalLink = withMetadata(link);
        Future<Void> output = provider == null ? Future.succeededFuture()
                : AbstractOutputProvider.closeTransfer(provider, target, terminalLink);
        Futures.join(input, output).onComplete(ignored -> {
            Throwable error = addFailure(cause, input.cause());
            error = addFailure(error, output.cause());
            if (error != null && receiverAcknowledged) {
                var afterAck = new StreamTransferException("Receiver acknowledged the complete transfer, but local cleanup failed",
                        target, expectedSize, acknowledgedPosition);
                afterAck.initCause(error);
                error = afterAck;
            }
            if (target instanceof AbstractOutputTarget<?> destination) destination.observeTransfer(null, null);
            synchronized (this) {
                phase = Phase.DONE;
            }
            if (error == null) {
                notify(chain.onChainLinkTransferComplated(), link);
                notify(chain.onChainTransferComplated(), link);
            } else {
                terminalLink.setCause(error);
                notify(chain.onChainLinkTransferException(), terminalLink);
            }
        });
    }

    private ChainLink withMetadata(ChainLink link) {
        if (link != null) return link;
        ChainLink beforeFirstLink = new ChainLink();
        beforeFirstLink.setChainInfo(chain.toJson());
        return beforeFirstLink;
    }

    private static Future<Void> close(Supplier<Future<Void>> operation) {
        return Future.future(result -> Futures.join(operation.get()).onComplete(joined -> {
            if (joined.succeeded()) result.tryComplete();
            else result.tryFail(joined.cause());
        }));
    }

    private static Throwable addFailure(Throwable first, Throwable next) {
        if (first == null) return next;
        if (next != null && next != first) first.addSuppressed(next);
        return first;
    }

    private static void notify(Handler<ChainLink> callback, ChainLink link) {
        if (callback == null) return;
        try {
            callback.handle(link);
        } catch (RuntimeException error) {
            System.getLogger(SingleTargetTransfer.class.getName()).log(System.Logger.Level.ERROR,
                    "Stream result observer failed", error);
        }
    }
}
