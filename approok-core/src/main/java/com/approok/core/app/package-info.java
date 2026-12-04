/**
 * Application bootstrap and runtime configuration. Prepare settings before constructing
 * an application. Register consumers and start application work from the successful
 * deployment callback.
 * {@snippet :
 * import com.approok.core.app.EventBusApplication;
 * import com.approok.core.app.AppRookConfig;
 *
 * static void deploy(String name, AppRookConfig settings) {
 *     var application = new EventBusApplication(name, settings);
 *     application.<EventBusApplication>deploy(result -> {
 *         if (result.succeeded()) {
 *             result.result().logger().info("Application ready");
 *         } else {
 *             System.err.println(result.cause());
 *         }
 *     });
 * }
 * }
 */
package com.approok.core.app;
