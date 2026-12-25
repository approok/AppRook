package com.approok.examples.auth;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.auth.AuthApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.lang.MemoryLangProvider;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.ExampleUsers;
import com.approok.observability.HealthCheckProvider;
import com.approok.security.AbstractJWTAuthProvider;
import com.approok.security.user.UserRepository;

/**
 * Runs the Auth example as a service using the Production JSON lifecycle.
 * Supply a temporary example user through APPROOK_AUTH_EXAMPLE_USERNAME,
 * APPROOK_AUTH_EXAMPLE_PASSWORD and APPROOK_AUTH_EXAMPLE_ROLE. The repository
 * keeps a password verifier in memory and is discarded on shutdown.
 * Use an AuthApp configuration with HTTPS, JWT signing, an explicit OTP mode
 * and enabled health checks on 127.0.0.1.
 */
public final class AuthServiceLauncher extends AbstractApplication implements AutoCloseable {
    private final ApplicationInitializer initializer = new ApplicationInitializer(new String[0], this);
    private final CompletableFuture<Void> started = new CompletableFuture<>();
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private final UserRepository users;
    private JsonObject healthSettings;
    private HealthCheckProvider health;

    private AuthServiceLauncher(UserRepository users) {
        this.users = users;
    }

    /**
     * Runs until the service is stopped or the launcher thread is interrupted.
     * @param args {@code -c --f <application.json>}
     * @throws Exception if startup or shutdown fails
     */
    public static void main(String[] args) throws Exception {
        run(args, System::getenv);
    }

    static void run(String[] args, Function<String, String> environment) throws Exception {
        boolean interrupted = false;
        try (var service = start(args, exampleUsers(environment))) {
            try {
                service.stopped.get();
            } catch (InterruptedException stopRequested) {
                interrupted = true;
            }
        } finally {
            // The runtime's shutdown waits must complete before we restore the flag.
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    static UserRepository exampleUsers(Function<String, String> environment) {
        String name = environment.apply("APPROOK_AUTH_EXAMPLE_USERNAME");
        String password = environment.apply("APPROOK_AUTH_EXAMPLE_PASSWORD");
        String role = environment.apply("APPROOK_AUTH_EXAMPLE_ROLE");
        if (name == null || name.isBlank() || password == null || password.isBlank() || role == null || role.isBlank()) {
            throw new IllegalArgumentException("Supply the example username, password and role");
        }
        return ExampleUsers.singleUser(name, password, role);
    }

    static AuthServiceLauncher start(String[] args, UserRepository users) throws Exception {
        if (args.length != 3 || !"-c".equals(args[0]) || !"--f".equals(args[1])) {
            throw new IllegalArgumentException("Use -c --f <application.json>");
        }
        if (!populated(users)) {
            throw new IllegalArgumentException("A populated example user repository is required");
        }
        var service = new AuthServiceLauncher(users);
        try {
            // Load explicitly so file and expansion failures reach the caller before init().
            try {
                service.initializer.setConfig(ExampleSupport.readConfig(null, args));
            } catch (JsonDecodeException invalid) {
                // A parser diagnostic may include configuration values.
                throw new IllegalArgumentException("Invalid AuthApp JSON");
            }
            var config = service.initializer.getConfig();
            service.healthSettings = validate(config);
            // The initializer treats probe failures as warnings. The service must
            // bind its own required probes successfully before opening HTTPS.
            config.remove("healthConfig");
            service.initializer.init();
            service.started.get(30, TimeUnit.SECONDS);
            return service;
        } catch (Exception failure) {
            try {
                service.close();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static boolean populated(UserRepository repository) {
        var records = repository == null ? null : repository.getUsers();
        return records != null && !records.isEmpty();
    }

    private static JsonObject validate(JsonObject config) {
        if (!"AuthApp".equals(config.getValue("type")) || config.getString("name", "").isBlank()
                || config.getJsonObject("eventBusConfig") == null || config.getJsonObject("authOptions") == null) {
            throw new IllegalArgumentException("AuthApp requires name, eventBusConfig and authOptions");
        }
        var endpoint = config.getJsonObject("endPointConfig");
        if (endpoint == null || !Boolean.TRUE.equals(endpoint.getValue("ssl"))
                || endpoint.getJsonObject("sslConfiguration") == null) {
            throw new IllegalArgumentException("AuthApp requires an HTTPS endpoint");
        }
        var health = config.getJsonObject("healthConfig");
        if (health == null || !Boolean.TRUE.equals(health.getValue("enabled"))
                || !"127.0.0.1".equals(health.getString("host", "127.0.0.1"))) {
            throw new IllegalArgumentException("Enable loopback health checks on 127.0.0.1");
        }
        return health;
    }

    @Override
    public ApplicationInitializer getApplicationInitializer() {
        return initializer;
    }

    @Override
    public void built(WiApplication runtime) {
        try {
            var auth = (AuthApplication) runtime;
            if (auth.getAppRookConfig().getSecurityProfile() != SecurityProfile.PRODUCTION) {
                throw new IllegalArgumentException("The Auth service requires Production");
            }
            var otp = auth.getAuthOptions().getOtpConfig();
            if (otp == null || otp.getMode() == null) {
                throw new IllegalArgumentException("Configure authOptions.otpConfig.mode for login");
            }
            ExampleSupport.prepareStandalone(auth);
            if (auth.lang() == null) auth.setLangProvider(new MemoryLangProvider(Locale.ENGLISH));
            // setUserRepository requires an initialized provider. Deploy also reads this
            // repository when it installs the final provider and validation consumer.
            auth.setAuthProvider(AbstractJWTAuthProvider.create(auth, auth.getAuthOptions(), users));
            auth.setUserRepository(users);
            if (!bound(auth)) throw new IllegalStateException("Auth user repository is unavailable");
            health = HealthCheckProvider.start(auth, healthSettings, () -> auth.isAcceptingHttpTraffic() && bound(auth));
            super.built(auth);
        } catch (Exception failure) {
            onBuildException(failure);
        }
    }

    private boolean bound(AuthApplication auth) {
        var provider = auth.getAuthProvider();
        return provider != null && auth.getUserRepository() == users && provider.getUserRepository() == users
                && users.getContext() == auth && populated(users);
    }

    @Override
    public void deployed(WiApplication runtime) {
        if (!bound((AuthApplication) runtime)) {
            onBuildException(new IllegalStateException("Auth user repository is unavailable"));
            return;
        }
        health.deployed();
        started.complete(null);
    }

    @Override
    public void onBuildException(Throwable failure) {
        started.completeExceptionally(failure);
    }

    @Override
    public void stop(Handler<AsyncResult<Void>> handler) {
        Thread.startVirtualThread(() -> {
            try {
                close();
            } catch (Exception failure) {
                handler.handle(Future.failedFuture(failure));
                return;
            }
            handler.handle(Future.succeededFuture());
        });
    }

    @Override
    public synchronized void close() throws Exception {
        if (stopped.isDone()) {
            stopped.get();
            return;
        }
        try {
            var runtime = getApplication();
            if (runtime != null) {
                try {
                    if (health != null) health.close();
                    ExampleSupport.<Void>await(runtime::stopApplication);
                } finally {
                    ExampleSupport.shutdown(runtime);
                }
            }
            stopped.complete(null);
        } catch (Exception failure) {
            stopped.completeExceptionally(failure);
            throw failure;
        }
    }
}
