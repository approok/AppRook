package provider.test.legacy;

import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import com.couchbase.client.core.env.TimeoutConfig;
import com.couchbase.client.java.Bucket;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.env.ClusterEnvironment;
import com.couchbase.client.java.query.QueryOptions;
import com.couchbase.client.java.query.QueryResult;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.FileUtil;
import com.approok.core.utils.AppRookUUID;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.couchbase.CouchBaseConenctionPool;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;
import com.approok.provider.couchbase.CouchBaseProvider;

public class TestCouchBase {
	protected static Cluster mCluster;

	public static void main(String[] args) {
		try {
			EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

			CouchBaseConnectionOptions couchBaseConnectionOptions = new CouchBaseConnectionOptions().setHost(java.util.Objects.requireNonNull(System.getenv("WILABS_COUCHBASE_HOST"), "Set WILABS_COUCHBASE_HOST"));
			couchBaseConnectionOptions.setPort(8091);
			couchBaseConnectionOptions.setManagerPort(8091);
			couchBaseConnectionOptions.setUser(java.util.Objects.requireNonNull(System.getenv("WILABS_COUCHBASE_USER"), "Set WILABS_COUCHBASE_USER"));
			couchBaseConnectionOptions.setPassword(java.util.Objects.requireNonNull(System.getenv("WILABS_COUCHBASE_PASSWORD"), "Set WILABS_COUCHBASE_PASSWORD"));

			ClusterEnvironment env = ClusterEnvironment.builder().timeoutConfig(TimeoutConfig.connectTimeout(Duration.ofSeconds(5)).kvTimeout(Duration.ofSeconds(5))).build();

			couchBaseConnectionOptions.setClusterEnvironment(env);

			DataSourceProviderBuilder.noSqlProvider().setContext(application).setConnectionType(ConnectionType.CouchBase)
					.setNoSQLConnectionPool(new CouchBaseConenctionPool().setConnectionOptions(couchBaseConnectionOptions)).build(res -> {
						if (res.succeeded()) {
							System.out.println("Succesfully conntected to CocuhBase -> localhost:8091");
							((CouchBaseProvider) res.result()).getConnection(hc -> {
								mCluster = hc.result();
								
								String q= 
										"SELECT e.mId,"
										+ "									       e.sId,"
										+ "									       e.dc,"
										+ "									       e.ed,"
										+ "									       e.lnc,"
										+ "									       e.ln,"
										+ "									       e.a"
										+ "									FROM ledgers.ledger.enn l\n"
										+ "									UNNEST l.entries e";
								
								long time = System.currentTimeMillis();
								QueryResult queryResult = mCluster.query(q);
								
								
								List<com.couchbase.client.java.json.JsonObject> result= queryResult.rowsAsObject();
								System.out.println("time ->" +(System.currentTimeMillis()-time));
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

	private static void testInsert(Bucket bucket, int ac) {
		try {

			JsonObject data = FileUtil.readFile(new File("resources/data.json")).toJsonObject();
			data.put("ledgerId", AppRookUUID.timeBasedUUID().toString());
			long time = System.currentTimeMillis();
			long totalTime = 0;
			long[] m = new long[ac];
			for (int i = 0; i < ac; i++) {
				time = System.currentTimeMillis();
				bucket.defaultCollection().insert(AppRookUUID.timeBasedUUID().toString(), com.couchbase.client.java.json.JsonObject.from(data.toMap()));
				m[i] = System.currentTimeMillis() - time;
				totalTime += m[i];
			}

			System.out.println("Atetmpts Count ->  " + ac);
			System.out.println("Total Time in MS ->  " + totalTime);
			System.out.println("Avg Time in MS ->  " + totalTime / ac);
			System.out.println("Per Sub Doc Count Size (Byte)->  " + data.toBuffer().length());
			System.out.println("Per Sub Doc Count->  " + data.size());
			System.out.println("Avg Detail->");
			for (long l : m) {
				System.out.println(l);
			}

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private static void testSelectFor(Bucket result) {
		testSelect(result, "01ec1bd8-b8d0-1085-a4b4-835fff69df11");

	}

	private static void testSelect(Bucket bucket, String ledgerId) {
		String query = ""+/**~!{*/""
				+ "SELECT ( SELECT e.mId, "
		  + "\r\n         e.md,"
		  + "\r\n         e.sId,"
		  + "\r\n         e.sd,"
		  + "\r\n         e.dc,"
		  + "\r\n         sum(e.a)"
		  + "\r\n  FROM l.entries e"
		  + "\r\n  GROUP BY e.mId, "
		  + "\r\n           e.md,"
		  + "\r\n           e.sId,"
		  + "\r\n           e.sd, "
		  + "\r\n           e.dc) tbRow"
		+ "\r\nFROM perftestcouchbase l"
		+ "\r\nwhere 	l.ledgerId in ?"
		+ "\r\n"/**}*/
		;

		
		long time = System.currentTimeMillis();
		QueryResult queryResult = mCluster.query(query,
				QueryOptions.queryOptions().parameters(com.couchbase.client.java.json.JsonArray.from(com.couchbase.client.java.json.JsonArray.from(Arrays.asList(ledgerId)))));

		List<JsonObject> result = new ArrayList<JsonObject>();

		List<com.couchbase.client.java.json.JsonObject> queryResultArray = queryResult.rowsAsObject();
		
		
		if (queryResultArray != null) {
			for (com.couchbase.client.java.json.JsonObject row : queryResultArray) {
				for (Object eRow : row.getArray("tbRow")) {
					com.couchbase.client.java.json.JsonObject je = (com.couchbase.client.java.json.JsonObject) eRow;
					result.add(new JsonObject(je.toMap()));
				}
			}
		}

		System.out.println("Total QueryTime Time -> " + (System.currentTimeMillis() - time));
	}

}
