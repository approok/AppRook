package com.approok.examples.management;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Locale;

import com.approok.auth.AuthApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.lang.MemoryLangProvider;
import com.approok.core.security.AccessEntry;
import com.approok.examples.support.ExampleUsers;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.AuthOptions;
import com.approok.security.CipherOptions;
import com.approok.security.OTPConfig;
import com.approok.security.type.AdditionalSecureLoginMode;
import com.approok.security.type.Algorithms;
import com.approok.security.user.UserRepository;
import com.approok.web.config.HttpServerConfig;

/** Configures the real AppRook authentication service with disposable signing material and one local user. */
final class DemoAuth {
    private static final String HOST = "127.0.0.1";
    static final String ROOT_PATH = "/auth";
    static final String USER_NAME = "demo";
    static final String PASSWORD_FILE = "auth-demo-password";

    private DemoAuth() {
    }

    static AuthApplication create(String name, AppRookConfig runtime, int httpPort, Path runDirectory) throws Exception {
        byte[] passwordBytes = new byte[24];
        new SecureRandom().nextBytes(passwordBytes);
        String password = Base64.getUrlEncoder().withoutPadding().encodeToString(passwordBytes);
        UserRepository users = ExampleUsers.singleUser(USER_NAME, password, "DEMO_USER");

        // The service loads this PKCS12 key during deploy. The launcher owns the run directory.
        LoopbackTls signingMaterial = LoopbackTls.create(runDirectory.resolve("auth-signing"));
        try {
            DemoManagement.writePrivate(runDirectory.resolve(PASSWORD_FILE), password);
        } catch (IOException | RuntimeException failure) {
            try {
                signingMaterial.close();
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }

        var auth = AuthOptions.keyStoreAuthOptions(signingMaterial.serverConfig(), Algorithms.RS256, false, 0);
        auth.setTokenLifeTime(15);
        auth.setTokenLifeTimeUnit(ChronoUnit.MINUTES);
        var otp = new OTPConfig();
        otp.setMode(AdditionalSecureLoginMode.DISABLED);
        auth.setOtpConfig(otp);

        var app = new AuthApplication(name, runtime) {
            @Override
            public UserRepository getUserRepository() {
                // AuthApplication initializes its JWT provider during deploy and reads the repository here.
                return users;
            }
        };
        var cipher = CipherOptions.defaultCipherOptions();
        cipher.setAllowAPIAccess(false);
        app.setLangProvider(new MemoryLangProvider(Locale.ENGLISH));
        app.setAuthOptions(auth);
        app.setCipherOptions(cipher);
        var endpoint = HttpServerConfig.of(HOST, httpPort, ROOT_PATH).withAccessEntry(AccessEntry.host(HOST));
        endpoint.setWorkerThreads(1);
        app.setEndPointConfig(endpoint);
        return app;
    }
}
