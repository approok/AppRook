package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;

import org.junit.jupiter.api.Test;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.logsearch.LogSearchConnectionOptions;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.postgresql.PgSQLConnectionOptions;
import com.approok.provider.postgresql.PgSQLConnectionPool;
import com.approok.provider.postgresql.PgSQLProvider;

/**
 * Checks which builder paths work when the Elasticsearch integration is absent.
 */
class OptionalElasticsearchDependencyTest {

    /** Creates the optional Elasticsearch dependency test fixture. */
    OptionalElasticsearchDependencyTest() {
    }
    /**
     * Verifies that existing providers can be built without the optional Elasticsearch classes.
     *
     * @throws Exception if the isolated class loader or builder fails to initialize
     */
    @Test
    void existingProviderBuildsWithNeitherTheElasticsearchAdapterNorAnElasticSdk() throws Exception {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.approok.provider.elasticsearch.ElasticsearchLogSearchProvider"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("co.elastic.clients.elasticsearch.ElasticsearchClient"));
        var pg = new PgSQLConnectionOptions().setHost("127.0.0.1").setPort(5432).setDatabase("unused");
        try (var pool = new PgSQLConnectionPool(null, pg, 1, false)) {
            var sql = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.PostgreSQL)
                    .setSqlConnectionPool(pool);
            assertInstanceOf(PgSQLProvider.class, TransactionContract.success(sql::build));
            var missing = TransactionContract.await(DataSourceProviderBuilder.logSearchProvider()
                    .setConnectionType(ConnectionType.Elasticsearch)
                    .setConnectionOptions(new LogSearchConnectionOptions(URI.create("http://127.0.0.1:9200"), "unused"))::build);
            assertTrue(missing.failed());
            assertInstanceOf(IllegalStateException.class, missing.cause());
            assertTrue(missing.cause().getMessage().contains("provider-elasticsearch"));
        }
    }
}
