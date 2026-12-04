package provider.test;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import org.bson.Document;

import com.mongodb.AuthenticationMechanism;
import com.mongodb.client.FindIterable;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.provider.mongodb.MongoDbConnectionPool;
import com.approok.provider.mongodb.MongoDbProvider;

public class TestMongoDb {

	public static void main(String[] args) {
		

		
		testConnectionNoUser();
	}

	public static void testConnectionNoUser() {

		try {

			EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

			MongoDbConnectionOptions mongoDbConnectionOptions = new MongoDbConnectionOptions().addHost(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_HOST"), "Set WILABS_MONGO_HOST"), java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_USER"), "Set WILABS_MONGO_USER"), java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_PASSWORD"), "Set WILABS_MONGO_PASSWORD"));
			mongoDbConnectionOptions.setDatabase(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_DATABASE"), "Set WILABS_MONGO_DATABASE"));
			mongoDbConnectionOptions.setAuthMechanism(AuthenticationMechanism.PLAIN);
			mongoDbConnectionOptions.setAuthenticationDb(null);
			mongoDbConnectionOptions.setAuthSource(null);
			//JsonObject data = FileUtil.readFile(new File("resources/data.json")).toJsonObject();

			DataSourceProviderBuilder.noSqlProvider().setContext(application).setConnectionType(ConnectionType.MongoDB)
					.setNoSQLConnectionPool(new MongoDbConnectionPool().setConnectionOptions(mongoDbConnectionOptions)).build(res -> {
						if (res.succeeded()) {
							System.out.println("Succesfully conntected to MongoDb -> localhost:27017");
							((MongoDbProvider) res.result()).getCollection(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_DATABASE"), "Set WILABS_MONGO_DATABASE"), "default", runCode -> {

							FindIterable<Document> a=	runCode.result().find();
									
							System.out.println(a.first());
									
							System.out.println("ok");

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

	public void testConnection1() {

		EventBusApplication application = new EventBusApplication("test", AppRookConfig.defaultConfig());

		MongoDbConnectionOptions mongoDbConnectionOptions = new MongoDbConnectionOptions().addHost(java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_HOST"), "Set WILABS_MONGO_HOST"), java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_USER"), "Set WILABS_MONGO_USER"), java.util.Objects.requireNonNull(System.getenv("WILABS_MONGO_PASSWORD"), "Set WILABS_MONGO_PASSWORD"));
		// mongoDbConnectionOptions.setSsl(true);

		/*
		 * DataSourceProviderBuilder.noSqlProvider().setContext(application).
		 * setConnectionType(ConnectionType.MongoDB) .setNoSQLConnectionPool(new
		 * MongoDbConnectionPool().setConnectionOptions(mongoDbConnectionOptions)).build
		 * (res -> { if (res.succeeded()) {
		 * System.out.println("Succesfully conntected to MongoDb -> localhost:27017");
		 * ((MongoDbProvider) res.result()).getCollection("test", "test", runCode -> {
		 * 
		 * try { Document document = new Document(); document.put("test 4", "test 4");
		 * runCode.result().insertOne(document); assertTrue(true); } catch (Exception e)
		 * { e.printStackTrace(); }
		 * 
		 * });
		 * 
		 * } else { assertTrue(false); res.cause().printStackTrace(); } });
		 * 
		 */

	}

}
