package com.approok.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ManagementAdminSetupTerminalTest {
    @TempDir
    Path temporary;

    @Test
    void refusesRedirectedStandardStreamsWithEitherConsoleProvider() throws Exception {
        verifyRefusal("java.base");
        verifyRefusal("jdk.internal.le");
    }

    private void verifyRefusal(String provider) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path userFile = temporary.resolve("users.json");
        var process = new ProcessBuilder(java.toString(), "-Djdk.console=" + provider,
                "-cp", classpath, ManagementAdminSetup.class.getName(), "test_admin", userFile.toString())
                .redirectErrorStream(true).start();
        try {
            process.getOutputStream().close();
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(1, process.exitValue(), output);
            assertTrue(output.contains("Run the setup command in an interactive terminal"), output);
            assertFalse(output.contains("Management password:"));
            assertFalse(Files.exists(userFile));
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
