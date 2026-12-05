package examples;

import com.approok.app.ApplicationBuilder;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;

/** Builds an event bus runtime and exercises its local logger after deployment. */
public class LocalLogProg {

	/** Creates a local log prog with default field values. */
	public LocalLogProg() {
	}
	/**
	 * Runs the local log prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		EventBusConfig eventBusConfig = new EventBusConfig();
		eventBusConfig.withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(false).name("local-log-1").setEventBusConfig(eventBusConfig)
				.build(EventBusApplication.class, handler -> {
					if (handler.succeeded()) {
						handler.result().<AppRookApplication>deploy(handlerDeploy -> {
							if (handlerDeploy.succeeded()) {
								testLocalLog(handlerDeploy.result());

							} else {
								handlerDeploy.cause().printStackTrace();
							}
						});
					}
				});
	}

	static int l = 0;

	private static void testLocalLog(AppRookApplication result) {
		try {
			result.periodic(h -> {
				result.logger().error(String.valueOf(l));
				l++;
			}, 100, 1000);

		} catch (Exception e) {
			e.printStackTrace();
		}

	}
}
