/**
 * Authentication service application and its HTTP controllers. Supply authentication and
 * cipher settings before deployment, then use the application context to access the
 * initialized provider.
 * {@snippet :
 * import com.approok.auth.AuthApplication;
 * import com.approok.core.app.AppRookConfig;
 * import com.approok.security.AuthOptions;
 * import com.approok.security.CipherOptions;
 *
 * static AuthApplication configure(String name, AuthOptions auth, CipherOptions cipher) {
 *     var service = new AuthApplication(name, AppRookConfig.defaultConfig());
 *     service.setAuthOptions(auth);
 *     service.setCipherOptions(cipher);
 *     return service;
 * }
 * }
 */
package com.approok.auth;
