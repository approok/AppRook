package com.approok.core.utils;

import com.approok.core.buffer.Buffer;

import java.io.*;
import java.nio.file.Files;
import java.util.stream.Stream;

/**
 * Reads text and binary file contents and writes buffer bytes to disk. File operations
 * open and close their own streams. Call them from a thread that can block on IO.
 */
public class FileUtil {

	/** Creates a helper for file operations. */
	public FileUtil() {
	}

	/**
	 * Reads UTF-8 lines into one string, dropping line separators. Opening failures are printed
	 * and produce an empty string. An I/O failure while consuming lines may propagate as an
	 * {@link UncheckedIOException}.
	 *
	 * @param file file to read
	 * @return text collected from the file
	 * @throws UncheckedIOException if an I/O error occurs while consuming the lines
	 * @throws IOException an I/O operation fails
	 */
	public static String readFileAsString(File file) throws IOException {

		StringBuilder builder = new StringBuilder();

		try (Stream<String> stream = Files.lines(file.toPath())) {

			stream.forEach((s) -> {
				builder.append(s);
			});

		} catch (IOException e) {
			e.printStackTrace();
		}
		return builder.toString();
	}

	/**
	 * Reads UTF-8 text by path using the same line handling as {@link #readFileAsString(File)}.
	 *
	 * @param file filesystem path
	 * @return concatenated UTF-8 lines
	 * @throws UncheckedIOException if an I/O error occurs while consuming the lines
	 * @throws IOException an I/O operation fails
	 */
	public static String readFileAsString(String file) throws IOException {
		return FileUtil.readFileAsString(new File(file));
	}

	/**
	 * Reads the full file into memory and closes the file before returning. An empty file yields
	 * an empty buffer. The caller owns the returned buffer and must release it after use.
	 *
	 * {@snippet :
	 * import java.io.IOException;
	 * import java.nio.file.Path;
	 * import com.approok.core.buffer.Buffer;
	 * import com.approok.core.utils.FileUtil;
	 *
	 * static byte[] readBytes(Path path) throws IOException {
	 *     Buffer data = FileUtil.readFile(path.toFile());
	 *     try {
	 *         return data.getBytes();
	 *     } finally {
	 *         data.release();
	 *     }
	 * }
	 * }
	 *
	 * @param file file to read
	 * @return caller-owned buffer containing the exact file bytes
	 * @throws IOException if the file cannot be opened or read
	 */
	public static Buffer readFile(File file) throws IOException {
		return Buffer.buffer(Files.readAllBytes(file.toPath()));
	}

	/**
	 * Writes the buffer's bytes to a file, replacing existing contents.
	 * @param buffer caller-owned source buffer
	 * @param file destination file
	 * @throws IOException if the file cannot be opened or written
	 */
	public static void write(Buffer buffer, File file) throws IOException {
		try (FileOutputStream outputStream = new FileOutputStream(file)) {
			outputStream.write(buffer.getBytes());
			outputStream.close();
		} catch (IOException e) {
			throw e;
		}

	}

}
