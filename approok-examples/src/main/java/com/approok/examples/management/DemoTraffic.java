package com.approok.examples.management;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.examples.management.DemoNode.Role;
import com.approok.examples.support.ExampleSupport;

/** Sends loopback traffic through the same HTTP, EventBus and TCP paths exposed by the demo nodes. */
final class DemoTraffic implements AutoCloseable {

    private static final long INTERVAL_SECONDS = 2;

    private final EventBusApplication clientContext;
    private final HttpClient https;
    private final List<Flow> flows;
    private final ScheduledExecutorService scheduler;
    private final DemoProbe probe;

    DemoTraffic(int basePort, Path directory, DemoProbe probe) throws Exception {
        this.probe = probe;
        https = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
                .sslContext(DemoProbe.trustCertificate(directory.resolve(DemoNode.PAYMENTS_CERTIFICATE))).build();
        clientContext = new EventBusApplication("demo-traffic-client", ExampleSupport.appRookConfig());
        URI payments = URI.create("https://" + DemoNode.HOST + ":" + Role.PAYMENTS.httpPort(basePort) + "/payments/status");
        flows = List.of(
                new Flow("Orders HTTP", () -> probe.verifyGatewayService("orders")),
                new Flow("Inventory HTTP", () -> probe.verifyGatewayService("inventory")),
                new Flow("Catalog HTTP", () -> probe.verifyGatewayService("catalog")),
                new Flow("Shipping HTTP", () -> probe.verifyGatewayService("shipping")),
                new Flow("Payments HTTPS", () -> DemoProbe.verifyService(https, payments, "payments")),
                new Flow("Orders EventBus dispatch", probe::verifyEventBus),
                new Flow("Catalog TCP", () -> DemoTcp.exchange(clientContext, Role.CATALOG, basePort)),
                new Flow("Shipping TCP", () -> DemoTcp.exchange(clientContext, Role.SHIPPING, basePort)));
        scheduler = Executors.newScheduledThreadPool(flows.size(), Thread.ofVirtual().name("demo-traffic-", 0).factory());
    }

    /** Checks a round trip for every flow before the launcher announces readiness. */
    void verify() throws Exception {
        for (Flow flow : flows) {
            try {
                flow.request().run();
            } catch (InterruptedException interrupted) {
                throw interrupted;
            } catch (Exception failure) {
                throw new IOException("Synthetic traffic check failed for " + flow.name(), failure);
            }
        }
    }

    /** Schedules each verified flow independently so a slow listener cannot stall the other transports. */
    void start() {
        for (Flow flow : flows) {
            scheduler.scheduleWithFixedDelay(() -> {
                try {
                    flow.request().run();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception failure) {
                    System.err.println("Demo traffic (" + flow.name() + "): " + failure.getMessage());
                }
            }, INTERVAL_SECONDS, INTERVAL_SECONDS, TimeUnit.SECONDS);
        }
        if (DemoNode.performanceExercise()) {
            for (int index = 0; index < 24; index++) {
                boolean fail = index % 3 == 0;
                scheduler.schedule(() -> {
                    try {
                        probe.verifyPerformanceSample(fail);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    } catch (IOException failure) {
                        System.err.println("Demo performance exercise: " + failure.getMessage());
                    }
                }, index + 1L, TimeUnit.SECONDS);
            }
        }
    }

    @Override
    public void close() throws Exception {
        scheduler.close();
        try {
            https.close();
        } finally {
            ExampleSupport.shutdown(clientContext);
        }
    }

    /**
     * Describes the source and destination of sample traffic.
     */
    private record Flow(String name, Request request) {
    }

    /**
     * Supplies a request operation for the demo traffic generator.
     */
    @FunctionalInterface
    private interface Request {
        void run() throws Exception;
    }
}
