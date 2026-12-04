package com.approok.test;

import com.approok.app.AbstractApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.log.LoggerApplication;
import com.approok.management.ManagementService;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.web.app.RestAPIApplication;

/** Configuration-driven example that exercises the management runtime and its lifecycle hooks. */
public class ManagemnetByConfigApp extends AbstractApplication {

	/** Creates a managemnet by configuration app with its default settings. */
	public ManagemnetByConfigApp() {
	}

	/**
	 * Launches the example with the application initializer.
	 *
	 * @param args configuration launch arguments, such as {@code -c --f path/to/config.json}
	 */
	public static void main(String[] args) {

		ManagementService managementService = new ManagementService(null, null);
		managementService.getClass().getClassLoader().getResource("site/a.txt");
		init(ManagemnetByConfigApp.class, args);
	}

	@Override
	public void built(WiApplication microservice) {
		MongoDbConnectionOptions mongoDbConnectionOptions = new MongoDbConnectionOptions().addHost(System.getenv().getOrDefault("APPROOK_DEMO_MONGODB_HOST", "127.0.0.1"), null, null);
		mongoDbConnectionOptions.setDatabase("demo_logs");

		((LoggerApplication) microservice).getLoggerConfig().setDataProviderConnectionOptions(mongoDbConnectionOptions);
		super.built(microservice);

	}

	@Override
	public void deployed(WiApplication wiApplication) {

		wiApplication.logger().info("test");

		((RestAPIApplication) wiApplication).webServer().onExceptionCaught(h -> {
			System.out.println(h.getClass());
		});

		generateLogs(wiApplication);


	}

	static int i = 0;

	private static void generateLogs(WiApplication result) {
		result.periodic(run -> {
			result.logger().info("info ->" + i);
			result.logger().error("error ->" + i);
			i++;
		}, 0, 1000);

	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {

	}

	@Override
	public void onBuildException(Throwable exception) {

	}

}
