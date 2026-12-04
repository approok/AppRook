package com.approok.provider.filesystem;

import com.approok.core.Context;
import com.approok.core.WiRetry;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class LocalFileSystemProviderMoveTest {
    private enum Method { ONE_FLAG, TWO_FLAGS, WAIT }

    private final LocalFileSystemProvider provider = new LocalFileSystemProvider();
    private final List<AsyncResult<Path>> outcomes = new ArrayList<>();
    @TempDir Path directory;
    private Path source;
    private Path target;
    private ManualRetryContext context;

    @BeforeEach
    void setUp() {
        source = directory.resolve("source");
        target = directory.resolve("target");
        var config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        context = new ManualRetryContext(config);
        provider.setContext(context);
    }

    @AfterEach
    void close() {
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    static Stream<Arguments> replacementOptions() {
        return Arrays.stream(Method.values()).flatMap(method ->
                Stream.of(Arguments.of(method, false), Arguments.of(method, true)));
    }

    private void move(Method method, boolean replace, boolean createParent) {
        switch (method) {
            case ONE_FLAG -> provider.move(source, target, replace, outcomes::add);
            case TWO_FLAGS -> provider.move(source, target, replace, createParent, outcomes::add);
            case WAIT -> provider.moveWaitOSIO(source, target, replace, createParent, outcomes::add);
        }
    }

    private void assertSuccess(Method method) {
        if (method == Method.WAIT) {
            assertTrue(outcomes.isEmpty(), "The move must wait for visibility");
            assertNotNull(context.tick);
            context.tick.run();
        }
        assertNull(context.tick);
        assertEquals(1, outcomes.size());
        assertTrue(outcomes.getFirst().succeeded());
        assertEquals(target, outcomes.getFirst().result());
    }

    private void assertMoveFailed() {
        assertNull(context.tick, "A failed move must not start a visibility check");
        assertEquals(1, outcomes.size());
        assertTrue(outcomes.getFirst().failed());
        assertInstanceOf(IOException.class, outcomes.getFirst().cause());
    }

    @ParameterizedTest
    @MethodSource("replacementOptions")
    void existingTargetHonorsReplacementOption(Method method, boolean replace) throws IOException {
        Files.writeString(source, "incoming");
        Files.writeString(target, "original");

        move(method, replace, true);

        if (replace) {
            assertSuccess(method);
            assertFalse(Files.exists(source));
            assertEquals("incoming", Files.readString(target));
        } else {
            assertMoveFailed();
            assertEquals("incoming", Files.readString(source));
            assertEquals("original", Files.readString(target));
        }
    }

    @ParameterizedTest
    @MethodSource("replacementOptions")
    void missingSourcePreservesExistingTarget(Method method, boolean replace) throws IOException {
        Files.writeString(target, "original");

        move(method, replace, false);

        assertMoveFailed();
        assertEquals("original", Files.readString(target));
    }

    @ParameterizedTest
    @MethodSource("replacementOptions")
    void movingOntoSameFilePreservesContents(Method method, boolean replace) throws IOException {
        Files.writeString(source, "original");
        target = source;

        move(method, replace, false);

        assertSuccess(method);
        assertEquals("original", Files.readString(target));
    }

    @ParameterizedTest
    @EnumSource(Method.class)
    void missingParentFailsWithoutCreatingDirectories(Method method) throws IOException {
        Files.writeString(source, "incoming");
        target = directory.resolve("outer/inner/target");

        move(method, false, false);

        assertMoveFailed();
        assertFalse(Files.exists(directory.resolve("outer")));
        assertEquals("incoming", Files.readString(source));
    }

    @ParameterizedTest
    @EnumSource(value = Method.class, names = {"TWO_FLAGS", "WAIT"})
    void createsNestedParentsWhenRequested(Method method) throws IOException {
        Files.writeString(source, "incoming");
        target = directory.resolve("outer/inner/target");

        move(method, false, true);

        assertSuccess(method);
        assertFalse(Files.exists(source));
        assertEquals("incoming", Files.readString(target));
    }

    @ParameterizedTest
    @EnumSource(value = Method.class, names = {"TWO_FLAGS", "WAIT"})
    void relativeTargetWithNoParentIsValid(Method method) throws IOException {
        // The archive supplies a private working directory for a single-component relative path.
        try (var fs = FileSystems.newFileSystem(directory.resolve("paths.zip"), Map.of("create", "true"))) {
            source = Files.writeString(fs.getPath("/source"), "incoming");
            target = fs.getPath("target");
            assertNull(target.getParent());

            move(method, false, true);

            assertSuccess(method);
            assertFalse(Files.exists(source));
            assertEquals("incoming", Files.readString(target));
        }
    }

    @Test
    void reportsExhaustedVisibilityChecksOnceWithTheirCause() throws IOException {
        Files.writeString(source, "incoming");
        move(Method.WAIT, false, false);
        assertTrue(outcomes.isEmpty());
        Path parked = Files.move(target, directory.resolve("parked"));

        for (int i = 1; i < 30; i++) {
            context.tick.run();
            assertTrue(outcomes.isEmpty());
        }
        context.tick.run();

        assertNull(context.tick);
        assertEquals(1, outcomes.size());
        assertTrue(outcomes.getFirst().failed());
        assertSame(context.exhausted, outcomes.getFirst().cause());
        assertFalse(Files.exists(source));
        assertEquals("incoming", Files.readString(parked));
    }

    @Test
    void missingContextFailsBeforeMoving() throws IOException {
        provider.setContext(null);
        Files.writeString(source, "incoming");
        Files.writeString(target, "original");

        move(Method.WAIT, true, false);

        assertEquals(1, outcomes.size());
        assertTrue(outcomes.getFirst().failed());
        assertEquals("incoming", Files.readString(source));
        assertEquals("original", Files.readString(target));
    }

    @Test
    void throwingMoveHandlerIsOnlyCalledOnce() throws IOException {
        Files.writeString(source, "incoming");
        var callbackFailure = new IllegalStateException("callback failed");

        var thrown = assertThrows(IllegalStateException.class, () ->
                provider.move(source, target, false, result -> {
                    outcomes.add(result);
                    throw callbackFailure;
                }));

        assertSame(callbackFailure, thrown);
        assertSuccess(Method.ONE_FLAG);
        assertEquals("incoming", Files.readString(target));
    }

    private static final class ManualRetryContext extends Context {
        private final IOException exhausted = new IOException("Visibility attempts exhausted");
        private Runnable tick;

        ManualRetryContext(AppRookConfig config) {
            super(config);
        }

        @Override
        public <T> long retry(WiRetry<T> controller, Handler<AsyncResult<T>> action, int count, int delay) {
            assertNull(tick);
            assertEquals(30, count);
            assertEquals(500, delay);
            controller.onComplate(result -> {
                tick = null;
                action.handle(result);
            });
            tick = new Runnable() {
                private int remaining = count;

                @Override
                public void run() {
                    controller.run();
                    if (--remaining == 0 && tick != null) {
                        controller.fail(exhausted);
                    }
                }
            };
            return 1;
        }
    }
}
