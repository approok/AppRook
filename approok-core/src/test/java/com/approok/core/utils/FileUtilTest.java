package com.approok.core.utils;

import com.approok.core.buffer.Buffer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class FileUtilTest {
    @Test void emptyFileReturnsAZeroLengthBuffer(@TempDir Path dir) throws Exception {
        Path path = Files.createFile(dir.resolve("empty.bin"));
        Buffer output = FileUtil.readFile(path.toFile());
        try {
            assertEquals(0, output.length());
        } finally {
            output.release();
        }
    }

    @Test void bytesWrittenToAFileCanBeReadBack(@TempDir Path dir) throws Exception {
        File file = dir.resolve("data.bin").toFile();
        byte[] contents = {0, 13, 10, -1};
        Buffer input = Buffer.buffer(contents);
        try {
            FileUtil.write(input, file);
        } finally {
            input.release();
        }

        Buffer output = FileUtil.readFile(file);
        try {
            assertArrayEquals(contents, output.getBytes());
        } finally {
            output.release();
        }
    }
}
