package provider.test.legacy;

import static com.mongodb.client.model.Filters.eq;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.bson.Document;
import org.bson.conversions.Bson;

import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.model.Aggregates;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.FileUtil;
import com.approok.core.utils.AppRookUUID;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.provider.mongodb.MongoDbConnectionPool;
import com.approok.provider.mongodb.MongoDbProvider;

public class TestMongo {

	public static void main(String[] args) {
		try {

			CertificateFactory fact = CertificateFactory.getInstance("X.509");
			FileInputStream is = new FileInputStream(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_CERTIFICATE"), "Set WILABS_MONGO_CERTIFICATE"));
			X509Certificate cer = (X509Certificate) fact.generateCertificate(is);
			System.out.println(cer.getPublicKey());
			TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
			KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
			ks.load(null);
			ks.setCertificateEntry("caCert", cer);
			tmf.init(ks);

			SSLContext sslContext = SSLContext.getInstance("TLS");
			sslContext.init(null, tmf.getTrustManagers(), null);
	

			EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

			MongoDbConnectionOptions mongoDbConnectionOptions = new MongoDbConnectionOptions()
					.addHost(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_HOST"), "Set WILABS_MONGO_HOST"), null, null);
			mongoDbConnectionOptions.setConnectTimeoutMS(5000);
			mongoDbConnectionOptions.setSocketTimeoutMS(5000);
			mongoDbConnectionOptions.setSocketTimeoutMS(5000);
			mongoDbConnectionOptions.setServerSelectionTimeoutMS(5000);

			mongoDbConnectionOptions.setSsl(true);
			mongoDbConnectionOptions.setSslInvalidHostNameAllowed(true);

			mongoDbConnectionOptions.getConfigurationProperties().put("sslCAFile", "c:/certs/test.cer");

			mongoDbConnectionOptions.setSslContext(sslContext);
		
			

			DataSourceProviderBuilder.noSqlProvider().setContext(application).setConnectionType(ConnectionType.MongoDB)
					.setNoSQLConnectionPool(new MongoDbConnectionPool().setConnectionOptions(mongoDbConnectionOptions))
					.build(res -> {
						if (res.succeeded()) {
							System.out.println("Succesfully conntected to MongoDb -> localhost:27017");
							((MongoDbProvider) res.result()).getCollection("test", "test", runCode -> {

								minTest(runCode.result());
								// testInsert(runCode.result(), 2);
								// selectTest(runCode.result());
							});

						} else {
							assertTrue(false);
							res.cause().printStackTrace();
						}
					});

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private static void minTest(MongoCollection<Document> result) {
		try {
			FindIterable<Document> iterDoc = result.find();
			MongoCursor<Document> it = iterDoc.iterator();
			while (it.hasNext()) {
				System.out.println(it.next());
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private static void selectTest(MongoCollection<Document> result) {

		long time = System.currentTimeMillis();

		Bson ag1 = Aggregates.match(eq("ledgerId", "demo"));
		Bson ag2 = Aggregates.match(eq("entries.mId", "100"));

		Bson uw = Aggregates.unwind("$entries");

		Document firstGroup = new Document("$group",
				new Document("_id",
						new Document("ci", "$entries.mId").append("md", "$entries.md").append("sId", "$entries.sId")
								.append("sd", "$entries.sd").append("dc", "$entries.dc"))
						.append("a", new Document("$sum", "$entries.a")));

		// Bson ag3 = Aggregates.group(firstGroup, Accumulators.sum("count", 1));
		Map<String, JsonObject> tb = new HashMap<String, JsonObject>();
		result.aggregate(Arrays.asList(ag1, uw, ag2)).forEach(item -> {

			System.out.println(item);
			Document groupItem = (Document) item.get("_id");

			String key = groupItem.getString("sId");

			JsonObject tbItem = tb.get(key);

			if (tbItem == null) {
				tbItem = new JsonObject(groupItem.toJson());
				tbItem.put("C", 0d);
				tbItem.put("D", 0d);
				tb.put(key, tbItem);
			}

			Object a = item.get("a");
			try {
				if (groupItem.getString("dc").equals("C")) {
					tbItem.put("C", tbItem.getDouble("C") + Double.valueOf(a.toString()));
				} else if (groupItem.getString("dc").equals("D")) {
					tbItem.put("D", tbItem.getDouble("D") + Double.valueOf(a.toString()));
				}

			} catch (Exception e) {
				System.out.println(e);
			}
		});

		System.out.println("Complex Query Time ->" + (System.currentTimeMillis() - time));
		System.out.println(tb.size());
	}

	private static void testInsert(MongoCollection<Document> mongoCollection, int ac) {
		try {

			JsonObject data = FileUtil.readFile(new File("resources/data.json")).toJsonObject();
			data.put("ledgerId", AppRookUUID.timeBasedUUID().toString());
			long time = System.currentTimeMillis();
			long totalTime = 0;
			long[] m = new long[ac];
			for (int i = 0; i < ac; i++) {
				time = System.currentTimeMillis();
				Json.encode(data);
				System.out.println(System.currentTimeMillis() - time);
				time = System.currentTimeMillis();
				data.encode();
				System.out.println(System.currentTimeMillis() - time);

				Document documentq = new Document(data.toMap());
				mongoCollection.insertOne(documentq);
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

}
