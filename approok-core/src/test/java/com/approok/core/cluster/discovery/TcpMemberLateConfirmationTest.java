package com.approok.core.cluster.discovery;

import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketImpl;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpMemberLateConfirmationTest {
    @Test
    void lateConfirmationAfterNormalCloseLeavesTheReplacementMemberAndRouteInPlace() throws Exception {
        String identity = "configured-member";
        var cluster = new Cluster();
        cluster.setNodes(new ConcurrentHashMap<>());
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(0, "127.0.0.1"));
        cluster.setCommunicationSpi(new CommunicationSpi(null, cluster, communication));
        var channels = new TcpMemberChannels(cluster);

        try (var first = new MemberTransports(); var replacement = new MemberTransports()) {
            var oldMember = node("first-instance");
            var firstAdmission = channels.expect(identity, first.discovery, oldMember.id());
            var firstWrite = first.outgoing.pendingWrite();
            var firstResult = channels.confirm(firstAdmission, oldMember, first.outgoing, () -> firstWrite);
            assertFalse(firstResult.isComplated(), "the first confirmation must still be provisional");
            assertTrue(cluster.getNodes().isEmpty());

            first.discovery.close();
            first.discovery.runCallbacks();
            first.outgoing.runCallbacks();
            assertTrue(first.discovery.closeFuture().isSuccess());
            assertTrue(first.outgoing.closeFuture().isSuccess(), "normal leave must close the provisional route");
            assertTrue(firstResult.isComplated());
            var closeFailure = assertInstanceOf(IOException.class, firstResult.cause());
            assertFalse(firstWrite.isDone(), "the simulated write must remain independently controlled");
            assertNull(channels.member(identity));
            assertTrue(cluster.getNodes().isEmpty());

            var currentMember = node("returning-instance");
            var replacementAdmission = channels.expect(identity, replacement.discovery, currentMember.id());
            var replacementWrite = replacement.outgoing.pendingWrite();
            var replacementResult = channels.confirm(replacementAdmission, currentMember, replacement.outgoing,
                    () -> replacementWrite);
            assertFalse(replacementResult.isComplated());
            replacementWrite.setSuccess();
            replacement.discovery.runCallbacks();
            replacement.outgoing.runCallbacks();
            assertTrue(replacementResult.isComplated());
            assertTrue(replacementResult.succeeded());
            assertSame(currentMember, channels.member(identity));
            assertSame(replacement.outgoing, currentMember.getComSocket());

            firstWrite.setSuccess();
            first.discovery.runCallbacks();
            first.outgoing.runCallbacks();
            replacement.discovery.runCallbacks();
            replacement.outgoing.runCallbacks();

            assertSame(closeFailure, firstResult.cause());
            assertTrue(replacementResult.succeeded());
            assertSame(currentMember, channels.member(identity));
            assertTrue(cluster.getNodes().size() == 1, "only the returning member should be published");
            assertSame(currentMember, cluster.getNodes().get(currentMember.id()));
            assertNull(cluster.getNodes().get(oldMember.id()));
            assertSame(replacement.outgoing, currentMember.getComSocket());
            assertFalse(replacement.discovery.closeFuture().isDone());
            assertFalse(replacement.outgoing.closeFuture().isDone());
        }
    }

    private static ClusterNode node(String id) {
        var member = new ClusterNode();
        member.setId(id);
        return member;
    }

    private static final class MemberTransports implements AutoCloseable {
        final MemoryMessageSocket discovery = new MemoryMessageSocket();
        final MemoryMessageSocket outgoing = new MemoryMessageSocket();

        MemberTransports() throws SocketException {}

        @Override public void close() {
            discovery.release();
            outgoing.release();
        }
    }

    private static final class MemoryMessageSocket extends TCPMessageSocket {
        private final EmbeddedChannel state = new EmbeddedChannel();

        MemoryMessageSocket() throws SocketException {
            super(null, new InMemorySocketChannel());
        }

        ChannelPromise pendingWrite() { return state.newPromise(); }
        void runCallbacks() { state.runPendingTasks(); }
        void release() { state.finishAndReleaseAll(); }

        @Override public boolean isActive() { return state != null && state.isActive(); }
        @Override public boolean isOpen() { return state != null && state.isOpen(); }
        @Override public EventLoop eventLoop() { return state.eventLoop(); }
        @Override public ChannelFuture closeFuture() { return state.closeFuture(); }
        @Override public ChannelFuture close() { return state.close(); }
    }

    // The TCPMessageSocket constructor needs an NIO channel. None of this adapter's methods
    // can create a native socket, and all lifecycle futures belong to the EmbeddedChannel.
    private static final class InMemorySocketChannel extends SocketChannel {
        private final Socket options = new Socket((SocketImpl) null) {
            @Override public void setTcpNoDelay(boolean enabled) {}
        };

        InMemorySocketChannel() throws SocketException {
            super(SelectorProvider.provider());
        }

        @Override public Socket socket() { return options; }
        @Override protected void implCloseSelectableChannel() {}
        @Override protected void implConfigureBlocking(boolean blocking) {}
        @Override public Set<SocketOption<?>> supportedOptions() { return Set.of(); }
        @Override public boolean isConnected() { return false; }
        @Override public boolean isConnectionPending() { return false; }
        @Override public java.net.SocketAddress getRemoteAddress() { return null; }
        @Override public java.net.SocketAddress getLocalAddress() { return null; }
        @Override public SocketChannel bind(java.net.SocketAddress address) { throw unexpectedIo(); }
        @Override public boolean connect(java.net.SocketAddress address) { throw unexpectedIo(); }
        @Override public boolean finishConnect() { throw unexpectedIo(); }
        @Override public SocketChannel shutdownInput() { throw unexpectedIo(); }
        @Override public SocketChannel shutdownOutput() { throw unexpectedIo(); }
        @Override public <T> SocketChannel setOption(SocketOption<T> name, T value) { throw unexpectedIo(); }
        @Override public <T> T getOption(SocketOption<T> name) { throw unexpectedIo(); }
        @Override public int read(ByteBuffer buffer) { throw unexpectedIo(); }
        @Override public int write(ByteBuffer buffer) { throw unexpectedIo(); }
        @Override public long read(ByteBuffer[] buffers, int offset, int count) { throw unexpectedIo(); }
        @Override public long write(ByteBuffer[] buffers, int offset, int count) { throw unexpectedIo(); }

        private static AssertionError unexpectedIo() {
            return new AssertionError("Synthetic member transport attempted network I/O");
        }
    }
}
