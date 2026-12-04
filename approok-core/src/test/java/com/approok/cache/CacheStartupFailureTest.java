package com.approok.cache;

import com.approok.core.app.*;
import com.approok.core.async.*;
import com.approok.core.cluster.*;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class CacheStartupFailureTest {
    @TempDir Path root;

    private final class App extends EventBusApplication implements AutoCloseable {
        boolean reachedJoin;
        RuntimeException joinFailure;
        App() { this(true); }
        App(boolean durable) {
            super("same-service", config(durable));
            setClusterConfig(new ClusterConfig("startup-test")
                    .setDiscoverySpiConfig(new DiscoveryConfig().setDiscoveryType(DiscoveryType.TCP))
                    .setCommunicationSpiConfig(new CommunicationSpiConfig(SocketAddress.inetSocketAddress(44901, "127.0.0.1"))));
        }
        @Override public void joinCluster(Handler<AsyncResult<Cluster>> handler) {
            reachedJoin = true;
            if (joinFailure != null) handler.handle(Future.failedFuture(joinFailure));
            // Successful lock acquisition is enough here; no sockets or external discovery service.
        }
        @Override public void close() {
            if (caching() != null) caching().closeReplication();
            getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
    private AppRookConfig config(boolean durable) {
        var config = new AppRookConfig(); config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        if (durable) config.setCachePersistenceDirectory(root.toString());
        return config;
    }

    @Test void defaultDeploymentDoesNotAcquirePersistenceLocksForSameNameInstances() {
        try (var one = new App(false); var two = new App(false)) {
            one.deploy(unexpected -> fail("First default instance should reach join"));
            two.deploy(unexpected -> fail("Second default instance should reach join"));
            assertTrue(one.reachedJoin); assertTrue(two.reachedJoin);
            assertNull(one.getCacheReplicationIdentity()); assertNull(two.getCacheReplicationIdentity());
        }
    }

    @Test void lockFailureReachesDeployCallbackOnceEvenIfTheCallbackThrows() {
        try (var owner = new App(); var duplicate = new App()) {
            owner.deploy(result -> fail("Owner must stop at the controlled join boundary"));
            assertTrue(owner.reachedJoin);
            AtomicInteger calls = new AtomicInteger(); AtomicReference<Throwable> failure = new AtomicReference<>();
            duplicate.deploy(result -> {
                calls.incrementAndGet(); assertTrue(result.failed()); failure.set(result.cause());
                throw new IllegalStateException("User callback failure");
            });
            assertEquals(1, calls.get()); assertNotNull(failure.get());
            assertTrue(failure.get().getMessage().contains("Cannot open durable cache storage"));
            assertNotNull(failure.get().getCause()); assertFalse(duplicate.reachedJoin);
        }
    }

    @Test void failedJoinReleasesTheAcquiredPersistenceLockBeforeNotifyingCaller() {
        try (var failed = new App()) {
            failed.joinFailure = new IllegalStateException("Discovery unavailable");
            AtomicInteger calls = new AtomicInteger();
            failed.deploy(result -> {
                calls.incrementAndGet(); assertSame(failed.joinFailure, result.cause());
                try (var replacement = new App()) {
                    replacement.deploy(unexpected -> fail("Replacement should acquire the released lock and reach join"));
                    assertTrue(replacement.reachedJoin);
                }
            });
            assertEquals(1, calls.get());
        }
    }
}
