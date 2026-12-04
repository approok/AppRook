/**
 * Management endpoints and telemetry collection for an AppRook deployment. Provision the
 * local administrator file and configure a TLS listener before deploying the application.
 * {@snippet :
 * import com.approok.core.app.AppRookConfig;
 * import com.approok.management.ManagementApplication;
 * import com.approok.management.ManagementConfig;
 * import com.approok.web.config.HttpServerConfig;
 *
 * static ManagementApplication configure(String name, HttpServerConfig tlsEndpoint, String userFile) {
 *     var settings = new ManagementConfig();
 *     settings.setUserFile(userFile);
 *     var application = new ManagementApplication(name, AppRookConfig.defaultConfig());
 *     application.setManagementConfig(settings);
 *     application.setEndPointConfig(tlsEndpoint);
 *     return application;
 * }
 * }
 */
package com.approok.management;
