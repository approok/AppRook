package com.approok.test;

import java.io.File;
import java.time.Duration;
import java.util.List;

import org.postgresql.util.PGobject;

import com.couchbase.client.core.env.TimeoutConfig;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.env.ClusterEnvironment;
import com.couchbase.client.java.json.JsonObject;
import com.couchbase.client.java.query.QueryResult;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.utils.AppRookUUID;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.couchbase.CouchBaseConenctionPool;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;
import com.approok.provider.couchbase.CouchBaseProvider;
import com.approok.provider.yugabytedb.YgSQLConnectionOptions;
import com.approok.provider.yugabytedb.YgSQLConnectionPool;
import com.approok.security.Cipher;

/** Copies synthetic documents from a local Couchbase bucket into YugabyteDB. */
public class CassandraTest {

	/** Creates the database import example. */
	public CassandraTest() {
	}
	/** Cluster. */
	protected static Cluster mCluster;

	/**
	 * Runs the configured data-provider experiment.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {

		try {
			String couchbasePassword = DemoEnvironment.require("APPROOK_DEMO_COUCHBASE_PASSWORD");
			String yugabytePassword = DemoEnvironment.require("APPROOK_DEMO_YUGABYTE_PASSWORD");
			File examplePublicKey = new File(DemoEnvironment.require("APPROOK_DEMO_RSA_PUBLIC_KEY"));
			File examplePrivateKey = new File(DemoEnvironment.require("APPROOK_DEMO_RSA_PRIVATE_KEY"));

			EventBusApplication application = new EventBusApplication("demo-database-import", AppRookConfig.defaultConfig());

			CouchBaseConnectionOptions couchBaseConnectionOptions = new CouchBaseConnectionOptions().setHost(System.getenv().getOrDefault("APPROOK_DEMO_COUCHBASE_HOST", "127.0.0.1"));
			couchBaseConnectionOptions.setPort(8091);
			couchBaseConnectionOptions.setManagerPort(8091);
			couchBaseConnectionOptions.setUser(System.getenv().getOrDefault("APPROOK_DEMO_COUCHBASE_USER", "demo_couchbase"));
			couchBaseConnectionOptions.setPassword(couchbasePassword);

			ClusterEnvironment env = ClusterEnvironment.builder().timeoutConfig(TimeoutConfig.connectTimeout(Duration.ofSeconds(5)).kvTimeout(Duration.ofSeconds(5))).build();

			couchBaseConnectionOptions.setClusterEnvironment(env);

			DataSourceProviderBuilder.noSqlProvider().setContext(application).setConnectionType(ConnectionType.CouchBase)
					.setNoSQLConnectionPool(new CouchBaseConenctionPool().setConnectionOptions(couchBaseConnectionOptions)).build(res -> {
						if (res.succeeded()) {
							System.out.println("Succesfully conntected to CocuhBase -> localhost:8091");
							((CouchBaseProvider) res.result()).getConnection(hc -> {
								mCluster = hc.result();

								String q = "SELECT * FROM demo_documents LIMIT 20";

								long time = System.currentTimeMillis();
								QueryResult queryResult = mCluster.query(q);

								List<com.couchbase.client.java.json.JsonObject> result = queryResult.rowsAsObject();

								YgSQLConnectionOptions pgSQLConnectionOptions = new YgSQLConnectionOptions();
								pgSQLConnectionOptions.setHost(System.getenv().getOrDefault("APPROOK_DEMO_YUGABYTE_HOST", "127.0.0.1"));
								pgSQLConnectionOptions.setPort(5434);
								pgSQLConnectionOptions.setUser(System.getenv().getOrDefault("APPROOK_DEMO_YUGABYTE_USER", "demo_import"));
								pgSQLConnectionOptions.setDatabase(System.getenv().getOrDefault("APPROOK_DEMO_YUGABYTE_DATABASE", "demo_import"));
								pgSQLConnectionOptions.setPassword(yugabytePassword);

								Cipher cipher = new Cipher(examplePublicKey, examplePrivateKey, "RSA");
								cipher.init("RSA");
								DataSourceProviderBuilder.sqlProvider().setContext(application).setConnectionType(ConnectionType.YugaByteDB)
										.withCipher(cipher)
										.setSqlConnectionPool(new YgSQLConnectionPool(application, pgSQLConnectionOptions, 2, true)).build(res1 -> {

											try {
												for (JsonObject entry : result) {
													com.couchbase.client.java.json.JsonObject document = entry.getObject("demo_documents");
													
													PGobject json = new PGobject();
													json.setType("json");
													json.setValue(document.getArray("data").toString());

													String query = " "
															+ "INSERT INTO demo_import (id, tenant_id, data, reference_id, reference_code) "
															+ "VALUES (?, ?, ?::json, ?, ?)";

													QueryParameter parameter = QueryParameter.create();
													parameter.addString(AppRookUUID.randomUUID().toString());
													parameter.addInt(1);
													parameter.addValue(document.getArray("data").toString());

													parameter.addString("00000000-0000-4000-8000-000000000001");
													parameter.addString("DEMO-001");

													res1.result().executeQuery(query, parameter, l -> {
															if (l.failed()) l.cause().printStackTrace();
													});

												}

											} catch (Exception e) {
												e.printStackTrace();
											}

										});

								System.out.println("time ->" + (System.currentTimeMillis() - time));
								System.out.println();
							});

						} else {
							res.cause().printStackTrace();
						}
					});

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

}
