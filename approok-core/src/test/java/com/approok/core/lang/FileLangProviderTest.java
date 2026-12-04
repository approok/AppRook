package com.approok.core.lang;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FileLangProviderTest {
    @Test void loadsNestedTermsByFileLocaleAndFormatsTheirArguments(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("en-US.lng"), "{\"cart\":{\"items\":\"Items: %s\"}}");
        Files.writeString(dir.resolve("tr-TR.lng"), "{\"cart\":{\"items\":\"Ürün: %s\"}}");
        FileLangProvider provider = new FileLangProvider(new FileLangProviderConfig().setSourcePath(dir));
        provider.locale(Locale.US);
        assertEquals("Items: 3", provider.val("cart.items", 3));
        assertEquals("Ürün: 3", provider.val("cart.items", Locale.forLanguageTag("tr-TR"), 3));
        assertEquals("Items: %s", provider.val("cart.items"));
    }
}
