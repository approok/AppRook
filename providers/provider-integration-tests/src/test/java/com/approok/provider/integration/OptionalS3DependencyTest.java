package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.objectstorage.ObjectStorageConnectionOptions;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.postgresql.PgSQLConnectionOptions;
import com.approok.provider.postgresql.PgSQLConnectionPool;
import com.approok.provider.postgresql.PgSQLProvider;

/**
 * Checks which builder paths work when the S3 integration is absent.
 */
class OptionalS3DependencyTest {

    /** Creates the optional S3 dependency test fixture. */
    OptionalS3DependencyTest() {
    }
    /**
     * Verifies that a SQL provider can build without the optional S3 classes.
     *
     * @throws Exception if the isolated class loader or builder fails to initialize
     */
    @Test
    void existingSqlBuilderWorksWithoutTheS3AdapterOrSdk() throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.approok.provider.s3.S3ObjectStorageProvider"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("software.amazon.awssdk.services.s3.S3Client"));
        var pg = new PgSQLConnectionOptions().setHost("127.0.0.1").setPort(5432).setDatabase("unused");
        try (var pool = new PgSQLConnectionPool(null, pg, 1, false)) {
            var sql = DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.PostgreSQL)
                    .setSqlConnectionPool(pool);
            assertInstanceOf(PgSQLProvider.class, TransactionContract.success(sql::build));

            var missing = TransactionContract.await(DataSourceProviderBuilder.objectStorageProvider()
                    .setConnectionType(ConnectionType.S3)
                    .setConnectionOptions(ObjectStorageConnectionOptions.aws("unused", "us-east-1"))::build);
            assertTrue(missing.failed());
            assertInstanceOf(IllegalStateException.class, missing.cause());
            assertTrue(missing.cause().getMessage().contains("provider-s3"));
        }
    }
}
