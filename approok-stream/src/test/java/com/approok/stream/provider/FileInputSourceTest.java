package com.approok.stream.provider;

import com.approok.core.buffer.Buffer;
import com.approok.core.utils.UtilCompress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class FileInputSourceTest {
    @Test
    void chunksPreserveTheFileBytesAndStopAtEndOfInput(@TempDir Path dir) throws Exception {
        byte[] first = {1, 0, 3};
        byte[] last = {4, 5};
        Path file = Files.write(dir.resolve("input.bin"), new byte[]{1, 0, 3, 4, 5});
        for (boolean compressed : new boolean[]{false, true}) {
            FileInputSource source = new FileInputSource(file, compressed);
            try {
                source.setInputBufferSize(3);
                assertTrue(source.readNextBuffer());
                assertArrayEquals(first, bytes(source, compressed));
                assertTrue(source.readNextBuffer());
                assertArrayEquals(last, bytes(source, compressed));
                assertFalse(source.readNextBuffer());
                assertEquals(5, source.inputPosition());
                assertTrue(source.inputReadComplated());
            } finally {
                assertTrue(source.close().future().succeeded());
            }
            assertFalse(source.getChannel().isOpen());
        }
    }

    @Test
    void resetBeforeFirstReadStartsAtBeginning(@TempDir Path dir) throws Exception {
        Path file = Files.write(dir.resolve("input.bin"), new byte[]{1, 0, 3, 4, 5});
        FileInputSource source = new FileInputSource(file, false);
        try {
            source.setInputBufferSize(3);
            source.resetInput();
            assertEquals(0, source.inputPosition());
            assertTrue(source.readNextBuffer());
            assertArrayEquals(new byte[]{1, 0, 3}, bytes(source, false));
        } finally {
            assertTrue(source.close().future().succeeded());
        }
    }

    @Test
    void resetAfterReadingEmptyFileKeepsItAtEndOfInput(@TempDir Path dir) throws Exception {
        Path file = Files.createFile(dir.resolve("empty.bin"));
        FileInputSource source = new FileInputSource(file, false);
        try {
            assertFalse(source.readNextBuffer());
            source.resetInput();
            assertEquals(0, source.inputPosition());
            assertTrue(source.inputReadComplated());
            assertFalse(source.readNextBuffer());
        } finally {
            assertTrue(source.close().future().succeeded());
        }
    }

    @Test
    void resetAtEndRereadsChunksAndPreservesCallerBuffer(@TempDir Path dir) throws Exception {
        byte[] first = {1, 0, 3};
        byte[] last = {4, 5};
        Path file = Files.write(dir.resolve("input.bin"), new byte[]{1, 0, 3, 4, 5});
        for (boolean compressed : new boolean[]{false, true}) {
            FileInputSource source = new FileInputSource(file, compressed);
            try {
                source.setInputBufferSize(3);
                assertTrue(source.readNextBuffer());
                assertArrayEquals(first, bytes(source, compressed));
                assertTrue(source.readNextBuffer());
                Buffer saved = source.buffer();
                try {
                    assertArrayEquals(last, bytes(saved, compressed));
                    assertFalse(source.readNextBuffer());
                    source.resetInput();
                    assertEquals(0, source.inputPosition());
                    assertTrue(source.readNextBuffer());
                    assertArrayEquals(first, bytes(source, compressed));
                    assertArrayEquals(last, bytes(saved, compressed));
                    assertTrue(source.readNextBuffer());
                    assertArrayEquals(last, bytes(source, compressed));
                    assertFalse(source.readNextBuffer());
                    assertArrayEquals(last, bytes(saved, compressed));
                } finally {
                    saved.release();
                }
            } finally {
                assertTrue(source.close().future().succeeded());
            }
        }
    }

    @Test
    void firstReadAfterResetReappliesReadOffset(@TempDir Path dir) throws Exception {
        byte[] suffix = {3, 4, 5};
        Path file = Files.write(dir.resolve("input.bin"), new byte[]{1, 0, 3, 4, 5});
        FileInputSource source = new FileInputSource("offset", file, false, 2);
        try {
            assertTrue(source.readNextBuffer());
            assertArrayEquals(suffix, bytes(source, false));
            source.resetInput();
            assertEquals(0, source.inputPosition());
            assertTrue(source.readNextBuffer());
            assertArrayEquals(suffix, bytes(source, false));
            assertEquals(5, source.inputPosition());
        } finally {
            assertTrue(source.close().future().succeeded());
        }
    }

    private byte[] bytes(FileInputSource source, boolean compressed) throws Exception {
        Buffer buffer = source.buffer();
        try {
            return bytes(buffer, compressed);
        } finally {
            buffer.release();
        }
    }

    private byte[] bytes(Buffer buffer, boolean compressed) throws Exception {
        byte[] data = buffer.getBytes();
        return compressed ? UtilCompress.decompress(data) : data;
    }
}
