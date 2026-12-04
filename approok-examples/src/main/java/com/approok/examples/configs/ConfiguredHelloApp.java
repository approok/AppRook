package com.approok.examples.configs;

import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;

/** Changes a running application's greeting, runtime settings and log output through JSON. */
public final class ConfiguredHelloApp {

    private ConfiguredHelloApp() {
    }

    /**
     * Runs the included development profile, the demo profile or a user-provided configuration.
     *
     * @param args empty, {@code --profile demo}, or {@code -c --f <path>}
     * @throws Exception if loading, deployment or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        boolean demo = args.length == 2 && "--profile".equals(args[0]) && "demo".equals(args[1]);
        var config = demo
                ? ExampleSupport.readConfig("/examples/configs/hello-demo.json", new String[0])
                : ExampleSupport.readConfig("/examples/configs/hello-dev.json", args);
        try (var application = new ConfiguredStandalone(config)) {
            var app = application.start();
            var settings = app.appConfig();
            String greeting = settings.getString("greeting");
            String audience = settings.getString("audience", "developer");
            System.out.printf("%s, %s! (%s, %d context thread(s), %d worker thread(s))%n",
                    greeting, audience, app.name(), app.getAppRookConfig().getContextThreadCount(),
                    app.getAppRookConfig().getWorkerThreadCount());
            app.logger().info("The application is ready with settings from JSON.");
        }
    }
}
