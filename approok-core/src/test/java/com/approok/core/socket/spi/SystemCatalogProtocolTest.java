package com.approok.core.socket.spi;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.cluster.*;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SystemCatalogProtocolTest {
    static class ActiveSocket extends TCPMessageSocket { @Override public boolean isActive() { return true; } }
    @Test void requestsAndAcksRequireCurrentMembershipAndExactSocketWithoutUsingEventBus() throws Exception {
        var cluster = new Cluster(); cluster.setNodes(new ConcurrentHashMap<>());
        var spi = new CommunicationSpi(null, cluster, new CommunicationSpiConfig());
        var node = new ClusterNode(); node.setId("rest"); cluster.getNodes().put(node.id(), node);
        var first = new ActiveSocket(); var replacement = new ActiveSocket();
        try {
            node.setComSocket(first); var calls = new AtomicInteger();
            try (var registration = spi.registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE, request -> calls.incrementAndGet())) {
                var message = new TCPMessage().setCode(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE).setNodeId(node.id()).setSocket(first);
                spi.getMessageReceiveHandler().handle(message); assertEquals(1, calls.get());
                node.setComSocket(replacement); spi.getMessageReceiveHandler().handle(message); assertEquals(1, calls.get());
                message.setSocket(replacement); spi.getMessageReceiveHandler().handle(message); assertEquals(2, calls.get());
                message.setNodeId("forged"); spi.getMessageReceiveHandler().handle(message); assertEquals(2, calls.get());
                assertThrows(IllegalStateException.class, () -> spi.registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE, ignored -> {}));
                var ack = new TCPMessage().setCode(TcpMessageCode.TCP_HTTP_ROUTES_ACK).setNodeId(node.id()).setSocket(first);
                spi.addHandlerToRequestQueue(ack.getId(), "system", 2000, ignored -> calls.incrementAndGet());
                spi.getMessageReceiveHandler().handle(ack); assertEquals(2, calls.get());
                ack.setSocket(replacement); spi.getMessageReceiveHandler().handle(ack); assertEquals(3, calls.get());
                spi.getMessageReceiveHandler().handle(ack); assertEquals(3, calls.get(), "ack consumed exactly once");
                cluster.getNodes().remove(node.id()); message.setNodeId(node.id());
                spi.getMessageReceiveHandler().handle(message); assertEquals(3, calls.get());
            }
            try (var replacementHandler = spi.registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE, ignored -> {})) {}
            assertThrows(IllegalArgumentException.class, () -> spi.registerSystemHandler(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST, ignored -> {}));
        } finally { first.unsafe().closeForcibly(); replacement.unsafe().closeForcibly(); }
    }
}
