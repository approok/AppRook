package com.approok.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookConfig;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.security.AbstractJWTAuthProvider;
import com.approok.security.AuthOptions;
import com.approok.security.SecureObject;
import com.approok.security.type.Algorithms;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.UserRepository;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRoutingContext;

import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.CharsetUtil;

class AuthRejectionAndLogoutTest {
    @Test
    void failedPasswordResponsesIgnoreAccountPresenceAndSecondFactorSettings() throws Exception {
        withAuth((auth, controller, repository) -> {
            var user = new AbstractUser() {};
            user.setId("account-id");
            user.setUserName("existing-account");
            user.setPassword(SecureObject.pbkdf2(UUID.randomUUID().toString()));
            user.setOtpKey(SecureObject.base64(UUID.randomUUID().toString()));
            repository.setUsers(List.of(user));
            var wrong = new JsonObject().put("userName", user.getUserName()).put("password", UUID.randomUUID().toString());
            var absent = new JsonObject(wrong.encode()).put("userName", "absent-account");

            Response present = post(controller::login, "/login", wrong);
            Response missing = post(controller::login, "/login", absent);

            assertEquals(401, present.status());
            assertEquals(present, missing);
            var body = new JsonObject(present.body());
            assertEquals("authentication failed", body.getString("cause"));
            assertFalse(body.getBoolean("twoFAEnabled"));
        });
    }

    @Test
    void logoutExplainsWhenServerSideRevocationIsDisabled() throws Exception {
        withAuth((auth, controller, repository) -> {
            var response = post(controller::logout, "/logout",
                    new JsonObject().put("token", "client-discarded-token"));
            assertEquals(501, response.status());
            assertTrue(response.body().contains("manageTokens=true"));
            assertEquals(400, post(controller::logout, "/logout", new JsonObject()).status());
        });
    }

    private static void withAuth(Scenario test) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var auth = new AuthApplication("auth-regression", config);
        var repository = new UserRepository() {
            @Override public void initUsers() { setUsers(List.of()); }
        };
        var options = AuthOptions.secretAuothOptions(UUID.randomUUID().toString(), Algorithms.HS256, false, 0);
        try {
            auth.setAuthOptions(options);
            auth.setAuthProvider(AbstractJWTAuthProvider.create(auth, options, repository));
            auth.setUserRepository(repository);
            var controller = new ControllerAuth();
            controller.setWiApplication(auth);
            test.run(auth, controller, repository);
        } finally {
            auth.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            auth.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
        }
    }

    private static Response post(Consumer<HttpRoutingContext> handler, String path, JsonObject body) {
        var channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        var request = new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, path, true);
        request.setChannelContext(channel.pipeline().firstContext());
        request.setBody(Buffer.buffer(body.encode()));
        try {
            handler.accept(new HttpRoutingContext(request));
            channel.runPendingTasks();
            FullHttpResponse response = channel.readOutbound();
            assertNotNull(response);
            try {
                return new Response(response.status().code(), response.content().toString(CharsetUtil.UTF_8));
            } finally {
                response.release();
            }
        } finally {
            request.getBody().release();
            channel.finishAndReleaseAll();
        }
    }

    private record Response(int status, String body) {}

    @FunctionalInterface
    private interface Scenario {
        void run(AuthApplication auth, ControllerAuth controller, UserRepository repository);
    }
}
