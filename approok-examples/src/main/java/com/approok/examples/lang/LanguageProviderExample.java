package com.approok.examples.lang;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import com.approok.core.json.JsonObject;
import com.approok.core.lang.FileLangProvider;
import com.approok.core.lang.FileLangProviderConfig;
import com.approok.examples.support.ExampleSupport;

/** Loads localized messages from AppRook language files and reloads an edited translation. */
public final class LanguageProviderExample {
    private static final String RESOURCES = "/examples/lang/";
    private static final String WELCOME = "messages.welcome";
    private static final Locale TURKISH = Locale.forLanguageTag("tr-TR");

    private LanguageProviderExample() {
    }

    /**
     * Checks default and explicit locale lookups, a missing translation, and a catalog reload.
     * The bundled language files are copied into a temporary directory for the demonstration.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if the settings or catalogs cannot be accessed, a lookup differs, or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(RESOURCES + "language.json", args);
        if (!(settings.getValue("recipient") instanceof String recipient) || recipient.isBlank()) {
            throw new IllegalArgumentException("Set recipient to a non-blank string");
        }

        Path directory = Files.createTempDirectory("approok-language-example-");
        Path english = directory.resolve("en-US.lng");
        Path turkish = directory.resolve("tr-TR.lng");
        try (AutoCloseable removeDirectory = () -> Files.deleteIfExists(directory);
                AutoCloseable removeEnglish = () -> Files.deleteIfExists(english);
                AutoCloseable removeTurkish = () -> Files.deleteIfExists(turkish)) {
            copyCatalog(english);
            copyCatalog(turkish);

            var provider = new FileLangProvider(new FileLangProviderConfig().setSourcePath(directory));
            provider.locale(Locale.US);
            printVerified("en-US (default)", "Welcome, " + recipient + "!", provider.val(WELCOME, recipient));

            String expectedTurkish = "Hoş geldiniz, " + recipient + "!";
            printVerified("tr-TR (explicit)", expectedTurkish, provider.val(WELCOME, TURKISH, recipient));
            provider.locale(TURKISH);
            printVerified("tr-TR (default)", expectedTurkish, provider.val(WELCOME, recipient));
            printVerified("fr-FR (missing translation)", "[fr_FR] " + WELCOME, provider.val(WELCOME, Locale.FRANCE));

            var editedCatalog = new JsonObject().put("messages", new JsonObject().put("welcome", "Welcome back, %s!"));
            Files.writeString(english, editedCatalog.encode());
            provider.reload();
            printVerified("en-US (reloaded)", "Welcome back, " + recipient + "!", provider.val(WELCOME, Locale.US, recipient));
        }
        System.out.println("Language provider lookups and reload verified");
    }

    private static void copyCatalog(Path target) throws IOException {
        String resource = RESOURCES + target.getFileName();
        try (var input = LanguageProviderExample.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing bundled language catalog " + resource);
            }
            Files.copy(input, target);
        }
    }

    private static void printVerified(String label, String expected, String actual) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException(label + " returned an unexpected value for " + WELCOME + ": " + actual);
        }
        System.out.println(label + " = " + actual);
    }
}
