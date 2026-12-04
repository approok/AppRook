package com.approok.provider.filesystem;

import com.approok.core.async.AsyncResult;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalFileSystemProviderTest {
    @Test
    void readsBinaryContentsAndTruncatesThePreviousContentsOnWrite(@TempDir Path directory) throws Exception {
        var provider = new LocalFileSystemProvider();
        Path file = directory.resolve("data.bin");
        byte[] initial = {0, 42, -1};
        provider.writeFile(file, initial);
        assertArrayEquals(initial, Files.readAllBytes(file));
        assertArrayEquals(initial, provider.readFile(file));

        byte[] replacement = {-1};
        provider.writeFile(file, replacement);
        assertArrayEquals(replacement, provider.readFile(file));
    }

    @Test
    void movesBinaryContentsAndReportsCompletionOffline(@TempDir Path directory) throws Exception {
        byte[] data = {0, 42, -1};
        Path source = Files.write(directory.resolve("source.bin"), data);
        Path target = directory.resolve("target.bin");
        var outcomes = new ArrayList<AsyncResult<Path>>();

        new LocalFileSystemProvider().move(source, target, outcomes::add);

        assertEquals(1, outcomes.size());
        assertTrue(outcomes.getFirst().succeeded());
        assertEquals(target, outcomes.getFirst().result());
        assertFalse(Files.exists(source));
        assertArrayEquals(data, Files.readAllBytes(target));
    }
}
