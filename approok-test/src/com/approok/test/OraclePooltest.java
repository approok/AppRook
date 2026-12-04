package com.approok.test;

import io.vertx.oracleclient.OracleBuilder;
import io.vertx.oracleclient.OracleConnectOptions;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;

/** Runs a connection check against an operator-configured Oracle demo database. */
public class OraclePooltest {

	/** Creates the Oracle connection example. */
	public OraclePooltest() {
	}

	/** Runs a query against a caller-supplied demo account. */
	public static void main(String[] args) {
		OracleConnectOptions connectOptions = new OracleConnectOptions()
				.setPort(1521)
				.setHost(System.getenv().getOrDefault("APPROOK_DEMO_ORACLE_HOST", "127.0.0.1"))
				.setUser(DemoEnvironment.require("APPROOK_DEMO_ORACLE_USER"))
				.setDatabase(DemoEnvironment.require("APPROOK_DEMO_ORACLE_SERVICE"))
				.setPassword(DemoEnvironment.require("APPROOK_DEMO_ORACLE_PASSWORD"));

		Pool client = OracleBuilder.pool().connectingTo(connectOptions)
				.with(new PoolOptions().setMaxSize(5)).build();
		try {
			var result = client.query("SELECT 1 FROM dual").execute().toCompletionStage().toCompletableFuture().join();
			System.out.println("Oracle returned " + result.size() + " row");
		} finally {
			client.close().toCompletionStage().toCompletableFuture().join();
		}
	}
}
