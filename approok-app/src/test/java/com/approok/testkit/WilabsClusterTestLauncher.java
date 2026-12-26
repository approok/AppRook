package com.approok.testkit;

import com.approok.app.ApplicationBuilder;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;

/** Starts clustered test nodes on loopback with HTTP discovery. */
public final class WilabsClusterTestLauncher {
    private WilabsClusterTestLauncher() {}

    public record StartedApp(EventBusApplication app) implements AutoCloseable {
        @Override public void close() throws Exception {
            try {
                if (app.cluster() != null) {
                    var discovery = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
                    if (discovery != null && discovery.getHttpServer() != null) {
                        discovery.getHttpServer().stop();
                    }
                    WilabsClusterTestLauncher.<Void>await(app.cluster()::stop);
                }
            } finally {
                var contextStopped = app.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                var workerStopped = app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                contextStopped.get(5, SECONDS);
                workerStopped.get(5, SECONDS);
            }
        }
    }

    public static StartedApp startDiscoveryServer(String clusterName, SocketAddress listen, SocketAddress communication)
            throws Exception {
        var config = clusterConfig(clusterName, communication);
        config.getDiscoverySpiConfig().setHttpDiscoveryServerConfig(new HttpDiscoveryServerConfig()
                .setHost(listen.host()).setPort(listen.port()));
        return start("discovery-server", config);
    }

    public static StartedApp startClusterNode(String clusterName, String name, SocketAddress discovery, SocketAddress communication)
            throws Exception {
        var config = clusterConfig(clusterName, communication);
        config.getDiscoverySpiConfig().setDiscoveryServerAddress("http://" + discovery.host() + ":" + discovery.port()
                + HttpDiscoveryServerConfig.DEFAULT_HTTP_DISCOVERY_SERVER_ROOT_PATH + "/");
        return start(name, config);
    }

    private static ClusterConfig clusterConfig(String name, SocketAddress communication) {
        var config = new ClusterConfig(name);
        config.setSslConfiguration(new SslConfig().setSsl(false));
        config.setDiscoverySpiConfig(new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP));
        config.setCommunicationSpiConfig(new CommunicationSpiConfig(communication));
        return config;
    }

    private static StartedApp start(String name, ClusterConfig cluster) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var eventBus = new EventBusConfig();
        eventBus.withAccessEntry(AccessEntry.any());
        var builder = ApplicationBuilder.standart().name(name).setCluster(true)
                .setAppRookConfig(config).setClusterConfig(cluster).setEventBusConfig(eventBus);
        EventBusApplication app = await(handler -> builder.build(EventBusApplication.class, handler));
        var running = new StartedApp(app);
        try {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            return running;
        } catch (Exception failure) {
            try {
                running.close();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    public static <T> T await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var outcome = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) outcome.complete(result.result());
            else outcome.completeExceptionally(result.cause());
        });
        return outcome.get(15, SECONDS);
    }
}
