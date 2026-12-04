package com.approok.auth;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class AuthContextResolverTest {
    @Test
    void resolvesDirectAndEmbeddedAuthWithoutDeployingEitherApplication() throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var auth = new AuthApplication("auth-test", config);
        var host = new EventBusApplication("host-test", config);
        host.setAttributes(new HashMap<>());
        try {
            assertSame(auth, AuthContextResolver.resolve(auth));
            assertNull(AuthContextResolver.resolve(host));

            AuthContextResolver.setAuthContext(host, auth);
            assertSame(auth, AuthContextResolver.resolve(host));
        } finally {
            for (var app : List.of(host, auth)) {
                app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
                app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            }
        }
    }
}
