package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;

import com.mysql.cj.exceptions.OperationCancelledException;
import com.mysql.cj.jdbc.exceptions.MySQLStatementCancelledException;
import com.mysql.cj.jdbc.exceptions.SQLExceptionsMapping;

class TransactionContractTest {
    @Test
    void recognizesConnectorJCancellationWithoutSqlStateOnlyForMySql() {
        SQLException cancelled = SQLExceptionsMapping.translateException(new OperationCancelledException(), null);
        assertInstanceOf(MySQLStatementCancelledException.class, cancelled);
        assertNull(cancelled.getSQLState());

        assertTrue(TransactionContract.isStatementTimeout(SqlDatabase.MYSQL, cancelled));
        assertFalse(TransactionContract.isStatementTimeout(SqlDatabase.POSTGRESQL, cancelled));
        assertFalse(TransactionContract.isStatementTimeout(SqlDatabase.MYSQL, new SQLException(cancelled.getMessage())));
    }
}
