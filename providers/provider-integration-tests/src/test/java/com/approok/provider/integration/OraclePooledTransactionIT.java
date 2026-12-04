package com.approok.provider.integration;

/** Runs the Oracle contract and builder tests with pooled connections and their physical owners. */
class OraclePooledTransactionIT extends OracleTransactionIT {

    /** Creates an oracle pooled transaction it with default field values. */
    OraclePooledTransactionIT() {
    }
    /** Exercises OracleConnectionPoolDataSource and physical owner cleanup. */
    @Override boolean oraclePooled() { return true; }
}
