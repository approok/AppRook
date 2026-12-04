package com.approok.provider.cassandra;

import com.approok.provider.core.nosql.NoSQLConnectionOptions;

/** A Cassandra contact point, local data center and optional default keyspace. */
public final class CassandraConnectionOptions extends NoSQLConnectionOptions {
    private static final long serialVersionUID = 1L;
    private final String localDataCenter;
    private boolean tls;

    /** Creates settings for one seed. The driver discovers the rest of the topology. */
    public CassandraConnectionOptions(String host, int port, String localDataCenter) {
        setHost(host);
        setPort(port);
        this.localDataCenter = localDataCenter;
    }

    /** Enables TLS with the driver's JVM trust and server hostname verification. */
    public CassandraConnectionOptions withTls() {
        tls = true;
        return this;
    }

    String localDataCenter() {
        return localDataCenter;
    }

    boolean tls() {
        return tls;
    }

    @Override
    public void buildURL() {
        if (getHost() == null || getHost().isBlank() || getPort() < 1 || getPort() > 65535
                || localDataCenter == null || localDataCenter.isBlank()) {
            throw new IllegalArgumentException("Cassandra requires a contact point, native port and local data center");
        }
        if (getUser() != null || getPassword() != null) {
            if (!tls || getUser() == null || getUser().isBlank() || getPassword() == null) {
                throw new IllegalArgumentException("Cassandra credentials require TLS, a username and a password");
            }
        }
    }
}
