/**
 * Settings and context creation for TLS clients and servers. Pick key material for
 * local identity and trust material for peer validation. For hostname verification,
 * configure it before creating a client context and supply the peer's name when creating
 * the engine.
 * {@snippet :
 * import java.nio.file.Path;
 * import com.approok.core.socket.tcp.NetworkClientConfig;
 * import com.approok.core.tls.JksConfig;
 *
 * static NetworkClientConfig clientTls(Path trustFile, String password) {
 *     var trust = new JksConfig().setKeySotoreFile(trustFile).setPassword(password);
 *     var config = new NetworkClientConfig();
 *     config.setSsl(true).setTrustStoreConfig(trust).setHostnameVerification(true);
 *     return config;
 * }
 * }
 */
package com.approok.core.tls;
