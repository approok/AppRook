package com.approok.provider.mssql;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MsSQLConnectionOptionsTest {
    @Test
    void buildsDriverEndpointWithDatabaseInProperties() throws Exception {
        var options = new MsSQLConnectionOptions().setHost("database.example.invalid")
                .setPort(1444).setDatabase("inventory");
        options.setApplicationName("AppRook fixture");
        options.buildURL();

        assertEquals("jdbc:sqlserver://database.example.invalid:1444", options.getConnectionURL());
        assertEquals("inventory", options.getConfigurationProperties().getProperty("databaseName"));
        assertEquals("AppRook fixture", options.getConfigurationProperties().getProperty("applicationName"));
    }
}
