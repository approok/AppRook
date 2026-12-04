package com.approok.core.utils;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CompressUtilTest {
    @Test void returnsTheNumberOfExtractedArchiveEntries(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("count.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("nested/"));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("nested/data.bin"));
            zip.write(42);
            zip.closeEntry();
        }

        assertEquals(2, UtilCompress.decompressFile(archive, dir.resolve("out")));
    }

    @Test void extractsNestedFileAndPreservesItsBytes(@TempDir Path dir) throws Exception {
        Path archive = dir.resolve("input.zip");
        byte[] contents = {0, 42, -1};
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.putNextEntry(new ZipEntry("nested/data.bin"));
            zip.write(contents);
            zip.closeEntry();
        }

        Path output = dir.resolve("out");
        UtilCompress.decompressFile(archive, output);
        assertArrayEquals(contents, Files.readAllBytes(output.resolve("nested/data.bin")));
    }

    @Test void rejectsSiblingFileAndDirectoryDuringPathValidation(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectory(dir.resolve("out")).toRealPath();
        Path sibling = Files.createDirectory(root.resolveSibling("out-sibling"));
        Path marker = Files.writeString(sibling.resolve("marker"), "original");
        String directoryName = root.relativize(sibling).toString().replace('\\', '/') + "/";

        assertThrows(IOException.class, () -> UtilCompress.resolveZipTarget(root, new ZipArchiveEntry(directoryName)));
        assertThrows(IOException.class, () -> UtilCompress.resolveZipTarget(root, new ZipArchiveEntry(directoryName + "marker")));
        assertEquals("original", Files.readString(marker));
    }

    @Test void extractionRejectsAnAbsoluteNameEvenInsideTheDestination(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectory(dir.resolve("out"));
        Path target = root.resolve("nested/data.bin");
        Path archive = writeArchive(dir.resolve("input.zip"), target.toAbsolutePath().toString().replace('\\', '/'));

        assertThrows(IOException.class, () -> UtilCompress.decompressFile(archive, root));
        assertFalse(Files.exists(target.getParent()));
    }

    @Test void rejectsDirectoryLinkDuringPathValidation(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectory(dir.resolve("out")).toRealPath();
        Path sibling = Files.createDirectory(root.resolveSibling("other"));
        createTestLink(root.resolve("nested"), sibling);

        assertThrows(IOException.class, () -> UtilCompress.resolveZipTarget(root, new ZipArchiveEntry("nested/data.bin")));
        assertFalse(Files.exists(sibling.resolve("data.bin")));
    }

    @Test void rejectsExistingAndDanglingFileLinksDuringPathValidation(@TempDir Path dir) throws Exception {
        Path root = Files.createDirectory(dir.resolve("out")).toRealPath();
        Path marker = Files.writeString(root.resolveSibling("marker"), "original");
        createTestLink(root.resolve("data.bin"), marker);
        ZipArchiveEntry entry = new ZipArchiveEntry("data.bin");

        assertThrows(IOException.class, () -> UtilCompress.resolveZipTarget(root, entry));
        assertEquals("original", Files.readString(marker));
        Files.delete(marker);
        assertThrows(IOException.class, () -> UtilCompress.resolveZipTarget(root, entry));
        assertFalse(Files.exists(marker));
    }

    @Test void overwritesAnExistingRegularFile(@TempDir Path dir) throws Exception {
        Path archive = writeArchive(dir.resolve("input.zip"), "data.bin");
        Path root = Files.createDirectory(dir.resolve("out"));
        Path target = Files.writeString(root.resolve("data.bin"), "old contents");

        assertEquals(1, UtilCompress.decompressFile(archive, root));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(target));
    }

    @Test void callbackCanSkipAndRemapEntriesAndSignalsCompletion(@TempDir Path dir) throws Exception {
        Path archive = writeArchive(dir.resolve("input.zip"), "skip.bin", "keep.bin");
        Path defaultRoot = dir.resolve("out");
        Path selected = dir.resolve("chosen/renamed.bin");
        AtomicInteger finished = new AtomicInteger();

        int count = UtilCompress.decompressFile(archive, defaultRoot, (entry, destination) ->
                destination.handle(entry.getName().equals("keep.bin") ? selected.toFile() : null),
                ignored -> finished.incrementAndGet());

        assertEquals(0, count);
        assertEquals(1, finished.get());
        assertFalse(Files.exists(defaultRoot));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(selected));
    }

    private static Path writeArchive(Path archive, String... names) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(42);
                zip.closeEntry();
            }
        }
        return archive;
    }

    private static void createTestLink(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | FileSystemException unavailable) {
            assumeTrue(false, "Could not create a test symbolic link: " + unavailable.getMessage());
        }
    }
}
