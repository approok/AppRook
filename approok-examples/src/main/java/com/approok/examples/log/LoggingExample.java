package com.approok.examples.log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import com.approok.core.json.JsonObject;
import com.approok.core.log.ConsoleLogOutputProvider;
import com.approok.core.log.FileLogOutputConfig;
import com.approok.core.log.FileLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ExampleSupport;

/** Writes AppRook log records to the console and a local file using independent level filters. */
public final class LoggingExample {
    private static final String CONFIG = "/examples/log/logging.json";

    private LoggingExample() {
    }

    /**
     * Emits DEBUG, INFO, WARNING, and ERROR records, verifies the output of each provider,
     * and prints the path to the retained log file.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if a configuration or output check fails
     */
    public static void main(String[] args) throws Exception {
        JsonObject settings = ExampleSupport.readConfig(CONFIG, args);
        var console = ConsoleLogOutputProvider.defaultConsoleLogOutputProvider(levels(settings, "consoleLevels"));
        var directory = Files.createTempDirectory("approok-logging-example-");
        var fileConfig = new FileLogOutputConfig()
                .setLocalLogFilePath(directory.toString())
                .setLocalLogFileNamePattern("logging-example")
                .setMaximumLocalFileCount(1);
        fileConfig.setLogLevels(levels(settings, "fileLevels"));
        fileConfig.setEnableConsolePrint(false);

        // FileLogOutputProvider attaches a handler to the Java Util Logging global logger.
        var javaLogger = java.util.logging.Logger.getGlobal();
        var previousHandlers = List.of(javaLogger.getHandlers());
        boolean usedParentHandlers = javaLogger.getUseParentHandlers();
        FileLogOutputProvider file;
        List<Log> logs;
        var consoleBytes = new ByteArrayOutputStream();
        try {
            file = new FileLogOutputProvider(fileConfig);
            var logger = Logger.create().addLogOutputProvider(console).addLogOutputProvider(file);
            logs = writeLogs(logger, consoleBytes);
        } finally {
            for (var handler : javaLogger.getHandlers()) {
                if (!previousHandlers.contains(handler)) {
                    javaLogger.removeHandler(handler);
                    handler.close();
                }
            }
            javaLogger.setUseParentHandlers(usedParentHandlers);
        }

        String consoleOutput = consoleBytes.toString(StandardCharsets.UTF_8);
        System.out.print(consoleOutput);
        Path logFile = findLogFile(directory);
        verifyConsole(logs, console, consoleOutput);
        verifyFile(logs, file, logFile);
        System.out.println("Log file = " + logFile);
        System.out.println("Console and file log output verified");
    }

    private static List<LogLevel> levels(JsonObject settings, String key) {
        var selected = settings.getJsonArray(key);
        if (selected == null) {
            throw new IllegalArgumentException("Set " + key + " to an array of AppRook log levels");
        }
        return selected.getList(String.class).stream().map(LogLevel::valueOf).toList();
    }

    private static List<Log> writeLogs(Logger logger, ByteArrayOutputStream consoleBytes) {
        // Capture stdout only while this standalone launcher emits the sample records.
        PrintStream original = System.out;
        try (var capture = new PrintStream(consoleBytes, true, StandardCharsets.UTF_8)) {
            System.setOut(capture);
            try {
                return List.of(
                        logger.debug("Prepared the invoice batch"),
                        logger.info("Started the invoice import"),
                        logger.warn("Skipped a duplicate invoice"),
                        logger.error("Could not import an invoice with missing fields"));
            } finally {
                System.setOut(original);
            }
        }
    }

    private static Path findLogFile(Path directory) throws IOException {
        try (var files = Files.newDirectoryStream(directory, "*.log")) {
            var entries = files.iterator();
            if (entries.hasNext()) {
                return entries.next();
            }
        }
        throw new IOException("The file log provider did not create a log in " + directory);
    }

    private static void verifyConsole(List<Log> logs, ConsoleLogOutputProvider console, String output) {
        for (Log log : logs) {
            String levelAndMessage = "[" + log.getLogLevel() + "] -> " + log.getMessage();
            boolean matches = console.canBeWritten(log) ? output.contains(levelAndMessage)
                    : !output.contains(log.getMessage());
            if (!matches) {
                throw new IllegalStateException("Unexpected console output for " + log.getLogLevel());
            }
        }
    }

    private static void verifyFile(List<Log> logs, FileLogOutputProvider file, Path path) throws IOException {
        var expected = logs.stream().filter(file::canBeWritten)
                .flatMap(log -> Stream.of("<level>" + log.getLogLevel().getJavaLogLevel() + "</level>",
                        "<message>" + log.getMessage() + "</message>"))
                .toList();
        var actual = Files.readAllLines(path).stream().map(String::strip)
                .filter(line -> line.startsWith("<level>") || line.startsWith("<message>"))
                .toList();
        if (!expected.equals(actual)) {
            throw new IllegalStateException("Unexpected log levels or messages in " + path);
        }
    }
}
