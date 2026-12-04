package com.approok.core.cluster;

import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.async.Future;
import com.approok.core.type.TopologyChangeEventType;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ClusterTopologyListenerTest {
    @Test void observersCoexistWithPrimaryHandlerAndUnregisterIndependently() throws Exception {
        var cluster = new Cluster(); var primary = new AtomicInteger(); var observer = new AtomicInteger();
        cluster.setTopologyChangeHandler((type, node) -> { primary.incrementAndGet(); return Future.succeededFuture(); });
        var registration = cluster.addTopologyListener((type, node) -> { observer.incrementAndGet(); return Future.succeededFuture(); });
        cluster.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, new ClusterNode());
        assertEquals(1, primary.get()); assertEquals(1, observer.get());
        registration.close();
        cluster.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, new ClusterNode());
        assertEquals(2, primary.get()); assertEquals(1, observer.get());
    }
    @Test void failuresDoNotSuppressOtherObserversOrReplacePrimaryFailure() {
        var cluster = new Cluster(); var calls = new AtomicInteger();
        cluster.setTopologyChangeHandler((type, node) -> { throw new IllegalStateException("primary"); });
        cluster.addTopologyListener((type, node) -> { throw new IllegalArgumentException("observer"); });
        cluster.addTopologyListener((type, node) -> { calls.incrementAndGet(); return Future.succeededFuture(); });
        assertEquals("primary", assertThrows(IllegalStateException.class, () -> cluster.getTopologyChangeHandler()
                .topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, new ClusterNode())).getMessage());
        assertEquals(1, calls.get());
    }
}
