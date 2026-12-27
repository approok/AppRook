package com.approok.compatibility;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentSkipListSet;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.Context;

import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.Future;

/**
 * Set approok.compat.baselineJar and approok.compat.candidateJar together to
 * compile against the published Core JAR and run those classes against its
 * replacement. Without the pair, exercise isolation on the current build only.
 */
class LegacyCoreBinaryTest {
    @Test
    void compileAndRunInSeparateClasspaths(@TempDir Path output) throws Exception {
        String oldJar = System.getProperty("approok.compat.baselineJar");
        String newJar = System.getProperty("approok.compat.candidateJar");
        Path baseline = location(Context.class);
        Path candidate = baseline;
        if (oldJar != null || newJar != null) {
            assertTrue(oldJar != null && newJar != null, "Supply both Core JARs for binary acceptance");
            baseline = Path.of(oldJar).toRealPath();
            candidate = Path.of(newJar).toRealPath();
            assertTrue(Files.isRegularFile(baseline) && Files.isRegularFile(candidate));
            assertFalse(Files.mismatch(baseline, candidate) == -1, "Expected different Core JARs");
        }

        String consumer = LegacyCoreConsumer.class.getName();
        Path source = Path.of("src/test/java", consumer.replace('.', '/') + ".java");
        String compilePath = String.join(File.pathSeparator, baseline.toString(),
                location(EventLoopGroup.class).toString(), location(Future.class).toString());
        var diagnostics = new ByteArrayOutputStream();
        int exit = ToolProvider.getSystemJavaCompiler().run(null, diagnostics, diagnostics,
                "--release", "21", "-proc:none", "-encoding", "UTF-8", "--source-path", output.toString(),
                "--class-path", compilePath, "-d", output.toString(), source.toString());
        assertEquals(0, exit, () -> diagnostics.toString(StandardCharsets.UTF_8));
        System.out.println("Compiled legacy consumer against " + compilePath);

        // Exclude the reactor's classes and test-classes, including Maven's copy of the consumer.
        var runtime = new ArrayList<URL>();
        runtime.add(output.toUri().toURL());
        runtime.add(candidate.toUri().toURL());
        String dependencies = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        for (String entry : dependencies.split(File.pathSeparator)) {
            Path path = Path.of(entry);
            if (entry.endsWith(".jar") && !path.getFileName().toString().startsWith("approok-core-")) {
                runtime.add(path.toUri().toURL());
            }
        }
        var loadedJars = new ConcurrentSkipListSet<String>();
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        try (var loader = new URLClassLoader(runtime.toArray(URL[]::new), ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                Class<?> type = super.findClass(name);
                String path = type.getProtectionDomain().getCodeSource().getLocation().getPath();
                if (path.endsWith(".jar")) loadedJars.add(path.substring(path.lastIndexOf('/') + 1));
                return type;
            }
        }) {
            thread.setContextClassLoader(loader);
            Class<?> compiled = loader.loadClass(consumer);
            assertTrue(Files.isSameFile(output, location(compiled)));
            compiled.getMethod("main", String[].class).invoke(null, (Object) new String[] { candidate.toString() });
        } finally {
            thread.setContextClassLoader(previous);
            System.out.println("Legacy consumer loaded classes from " + loadedJars);
        }
    }

    private static Path location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}
