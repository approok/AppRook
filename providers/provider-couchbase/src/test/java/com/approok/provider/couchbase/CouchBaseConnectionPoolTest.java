package com.approok.provider.couchbase;

import com.couchbase.client.core.cnc.SimpleEventBus;
import com.couchbase.client.core.env.SeedNode;
import com.couchbase.client.core.util.ConnectionString;
import com.couchbase.client.core.util.ConnectionStringUtil;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.ClusterOptions;
import com.couchbase.client.java.env.ClusterEnvironment;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class CouchBaseConnectionPoolTest {
    private static ClusterEnvironment environment;

    @BeforeAll
    static void createEnvironment() {
        environment = ClusterEnvironment.builder().build();
    }

    @AfterAll
    static void closeEnvironment() {
        environment.shutdown();
    }

    @Test
    void passesAllConfiguredSeedAddressesAndPortsToDriver() throws Exception {
        var options = new CouchBaseConnectionOptions().setHost("legacy.example.invalid");
        options.setHosts(List.of("first.example.invalid:11210/8092", "second.example.invalid:11211/8093"));
        options.buildURL();

        assertEquals(Set.of(
                SeedNode.create("first.example.invalid").withKvPort(11210).withManagerPort(8092),
                SeedNode.create("second.example.invalid").withKvPort(11211).withManagerPort(8093)),
                driverSeeds(options));
    }

    @Test
    void leavesUnspecifiedPortsToTheDriverWhenPoolIsUsedDirectly() throws Exception {
        var options = new CouchBaseConnectionOptions();
        options.setHosts(List.of("first.example.invalid", "second.example.invalid:11211", "[2001:db8:0:0:0:0:0:1]:11212/8094"));

        assertEquals(Set.of(
                SeedNode.create("first.example.invalid"),
                SeedNode.create("second.example.invalid").withKvPort(11211),
                SeedNode.create("2001:db8:0:0:0:0:0:1").withKvPort(11212).withManagerPort(8094)),
                driverSeeds(options));
    }

    @Test
    void preservesExplicitSeedNodesWhenBuildingOptions() throws Exception {
        var options = new CouchBaseConnectionOptions();
        var seeds = Set.of(SeedNode.create("explicit.example.invalid").withKvPort(11213).withManagerPort(8095));
        options.setNodes(seeds);
        options.setHosts(List.of("listed.example.invalid"));
        options.buildURL();

        assertEquals(seeds, driverSeeds(options));
    }

    @Test
    void forwardsTheOriginalSingleHostString() throws Exception {
        String host = "couchbases://legacy.example.invalid:11207?io.networkResolution=external";
        var options = new CouchBaseConnectionOptions().setHost(host).setPort(11210);
        options.setManagerPort(8091);
        options.buildURL();

        assertEquals(host, driverConnectionString(options));
    }

    @Test
    void fallsBackToSingleHostWhenSeedListIsEmpty() throws Exception {
        var options = new CouchBaseConnectionOptions().setHost("legacy.example.invalid");
        options.setHosts(List.of());
        options.setNodes(Set.of());
        options.buildURL();

        assertEquals("legacy.example.invalid", driverConnectionString(options));
    }

    private static Set<SeedNode> driverSeeds(CouchBaseConnectionOptions options) throws Exception {
        var connectionString = ConnectionString.create(driverConnectionString(options));
        return ConnectionStringUtil.seedNodesFromConnectionString(
                connectionString, false, false, new SimpleEventBus(true));
    }

    private static String driverConnectionString(CouchBaseConnectionOptions options) throws Exception {
        options.setUser("test-user");
        options.setPassword("test-password");
        options.setClusterEnvironment(environment);
        var pool = new RecordingPool();
        pool.setConnectionOptions(options);
        pool.createConnection();
        return pool.connectionString;
    }

    private static final class RecordingPool extends CouchBaseConenctionPool {
        private String connectionString;

        @Override
        Cluster connectCluster(String connectionString, ClusterOptions options) {
            assertSame(environment, options.build().environment());
            this.connectionString = connectionString;
            return null;
        }
    }
}
