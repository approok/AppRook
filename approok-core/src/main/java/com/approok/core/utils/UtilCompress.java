package com.approok.core.utils;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.Adler32;
import java.util.zip.CheckedOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

/**
 * A compress helper class for the {@link Deflater} library
 * 
 * @author muharrem ugurelli
 *
 */
public class UtilCompress {

	/** Creates an util compress with default field values. */
	public UtilCompress() {

	}

	/**
	 * Compress the given data
	 *
	 * @param input input for this operation
	 * @param level in {@link Deflater }
	 * @return Compressed byte array
	 * @throws IOException if an I/O error occurs.
	 */
	public static byte[] compress(byte[] input, int level) throws IOException {
		try {

			Deflater compresser = new Deflater();
			compresser.setLevel(level);
			compresser.setInput(input);
			compresser.finish();

			ByteArrayOutputStream outputStream = new ByteArrayOutputStream(input.length);
			byte[] buffer = new byte[1024];
			while (!compresser.finished()) {
				int count = compresser.deflate(buffer);
				outputStream.write(buffer, 0, count);
			}
			outputStream.close();
			return outputStream.toByteArray();
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Same as the {@link #compress(byte[], int)} but the compressing level
	 * automatically set {@link Deflater #BEST_COMPRESSION}
	 *
	 * @param input input for this operation
	 * @return Compressed byte array
	 * @throws IOException if an I/O error occurs.
	 */
	public static byte[] compress(byte[] input) throws IOException {
		return compress(input, Deflater.BEST_COMPRESSION);
	}

	/**
	 * Decompress the given compressed data
	 *
	 * @param compressedData compressed data for this operation
	 * @return Decompressed byte array
	 * @throws IOException         if an I/O error occurs.
	 * @throws DataFormatException if the compressed data format is invalid
	 */
	public static byte[] decompress(byte[] compressedData) throws IOException, DataFormatException {
		try {
			Inflater decompresser = new Inflater();
			decompresser.setInput(compressedData);
			ByteArrayOutputStream outputStream = new ByteArrayOutputStream();

			byte[] buffer = new byte[1024];
			while (!decompresser.finished()) {
				int count = decompresser.inflate(buffer);
				outputStream.write(buffer, 0, count);
				if (count == 0) {
					break;
				}
			}
			outputStream.close();
			return outputStream.toByteArray();
		} catch (IOException | DataFormatException e) {
			throw e;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Zip the given files
	 *
	 * @param files the files to add to the ZIP archive
	 * @param zipFile zip file for this operation
	 * @return the zip files result
	 * @throws Exception the operation reports an error
	 */
	public static Path zipFiles(List<File> files, String zipFile) throws Exception {
		return UtilCompress.compressFile(files, Paths.get(zipFile));
	}

	/**
	 * Zip the given files
	 *
	 * @param files the files to add to the ZIP archive
	 * @param zipFile zip file for this operation
	 * @return the compress file result
	 * @throws Exception the operation reports an error
	 */
	public static Path compressFile(List<File> files, Path zipFile) throws Exception {
		try {

			FileOutputStream fout = new FileOutputStream(zipFile.toFile());

			CheckedOutputStream checksum = new CheckedOutputStream(fout, new Adler32());
			ZipOutputStream zout = new ZipOutputStream(checksum);

			for (File file : files) {
				FileInputStream fin = new FileInputStream(file);
				ZipEntry zipEntry = new ZipEntry(file.getName());
				zout.putNextEntry(zipEntry);
				int length;
				byte[] buffer1 = new byte[1024];
				while ((length = fin.read(buffer1)) > 0) {
					zout.write(buffer1, 0, length);
				}
				zout.closeEntry();
				fin.close();
			}

			zout.finish();
			zout.close();
			return zipFile;

		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * Zip the given files
	 *
	 * @param files the files to add to the ZIP archive
	 * @return the compress file to buffer result
	 * @throws Exception the operation reports an error
	 */
	public static Buffer compressFileToBuffer(List<File> files) throws Exception {
		try {

			ByteArrayOutputStream fout = new ByteArrayOutputStream();

			CheckedOutputStream checksum = new CheckedOutputStream(fout, new Adler32());
			ZipOutputStream zout = new ZipOutputStream(checksum);

			for (File file : files) {
				FileInputStream fin = new FileInputStream(file);
				ZipEntry zipEntry = new ZipEntry(file.getName());
				zout.putNextEntry(zipEntry);
				int length;
				byte[] buffer1 = new byte[1024];
				while ((length = fin.read(buffer1)) > 0) {
					zout.write(buffer1, 0, length);
				}
				zout.closeEntry();
				fin.close();
			}
			zout.finish();
			zout.close();
			return Buffer.buffer(fout.toByteArray());

		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Extracts relative ZIP entries under the destination's real path. Existing regular files
	 * are overwritten. The caller must control the destination tree during extraction.
	 * The method closes its archive and entry streams. If writing a file entry fails, the error is
	 * printed and the entry is skipped in the count. A failed write can leave partial output.
	 *
	 * @param compressedFile main ZIP file, with any split parts in the same directory
	 * @param unzipTarget extraction directory
	 * @return number of file and directory entries successfully extracted
	 * @throws IOException if an entry escapes the destination, names a link or special file
	 *         along its path, or a target directory cannot be created
	 * @throws Exception if the archive cannot be opened or closed
	 */
	public static int decompressFile(Path compressedFile, Path unzipTarget) throws Exception {
		try (ZipFile zipFile = ZipFile.builder().setMaxNumberOfDisks(getZipPartCount(compressedFile))
				.setFile(compressedFile.toFile()).get()) {
			Enumeration<ZipArchiveEntry> entries = zipFile.getEntries();
			if (!entries.hasMoreElements()) {
				return 0;
			}
			Path root = Files.createDirectories(unzipTarget).toRealPath();
			int entryCount = 0;
			while (entries.hasMoreElements()) {
				ZipArchiveEntry zipEntry = entries.nextElement();
				Path target = resolveZipTarget(root, zipEntry);
				Files.createDirectories(zipEntry.isDirectory() ? target : target.getParent());

				if (!zipEntry.isDirectory()) {
					try (InputStream input = zipFile.getInputStream(zipEntry);
							OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE,
									StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
						input.transferTo(output);
					} catch (Exception failure) {
						failure.printStackTrace();
						continue;
					}
				}
				entryCount++;
			}
			return entryCount;
		}
	}

	static Path resolveZipTarget(Path root, ZipArchiveEntry entry) throws IOException {
		Path relative;
		try {
			relative = root.getFileSystem().getPath(entry.getName()).normalize();
		} catch (InvalidPathException invalid) {
			throw new IOException("Invalid ZIP entry path", invalid);
		}
		if (relative.getRoot() != null || relative.startsWith("..")
				|| (relative.toString().isEmpty() && !entry.isDirectory())) {
			throw new IOException("ZIP entry must name a path within the extraction directory");
		}

		Path target = root;
		for (Path component : relative) {
			target = target.resolve(component);
			try {
				BasicFileAttributes attrs = Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
				if (attrs.isSymbolicLink() || attrs.isOther()) {
					throw new IOException("ZIP entry targets a link or special file: " + target);
				}
			} catch (NoSuchFileException missing) {
				// Descendants of the first missing component will be created under the checked parent.
				break;
			}
		}
		return root.resolve(relative);
	}

	/**
	 * Finds how many parts a split ZIP archive has.
	 * <p>
	 * It checks for multipart ZIP files like .z01, .z02, ..., .zip in the same
	 * directory. If it's not a split archive, returns 1.
	 *
	 * @param zipFilePath Path to the main .zip file
	 * @return Number of parts in the split archive, or 1 if not split
	 */
	public static int getZipPartCount(Path zipFilePath) {
		File zipFile = zipFilePath.toFile();

		if (!zipFile.exists() || !zipFile.isFile()) {
			throw new IllegalArgumentException("The given path is not a valid file: " + zipFilePath);
		}

		String baseName = zipFile.getName().replaceFirst("\\.zip$", "");
		File dir = zipFile.getParentFile();

		if (dir == null) {
			dir = new File(".");
		}

		File[] parts = dir.listFiles((d, name) -> name.matches(baseName + "\\.z\\d{2}") || name.equals(baseName + ".zip"));

		if (parts == null || parts.length == 0) {
			return 1;
		}

		return parts.length;
	}

	/**
	 * Reads entries in order from a ZIP stream and lets a callback choose the output path for each.
	 * The callback-driven extraction can continue after this method returns. Observe normal end of
	 * input through {@code handlerFinish}. A failure inside entry processing is printed and can stop
	 * extraction before the finish callback.
	 *
	 * @param compressedFile ZIP archive to read
	 * @param unzipTarget legacy destination argument. The entry handler may select files outside
	 *        this directory and is responsible for validating each selected path
	 * @param handlerEntry callback that supplies a target or skips the entry
	 * @param handlerFinish callback invoked with {@code null} at end of input or on a stream-read failure
	 * @return {@code 0}, independent of the number of extracted entries
	 * @throws Exception if opening the archive or initiating extraction fails
	 */
	public static int decompressFile(Path compressedFile, Path unzipTarget, ZipEntryHandler handlerEntry, Handler<Void> handlerFinish) throws Exception {
		try {
			ZipInputStream zis = new ZipInputStream(new FileInputStream(compressedFile.toFile()));

			int entryCount = 0;

			handleZipEntrySpi(unzipTarget, handlerEntry, handlerFinish, zis);

			return entryCount;

		} catch (Exception e) {
			throw e;
		}

	}

	private static void handleZipEntrySpi(Path unzipTarget, ZipEntryHandler entryHandler, Handler<Void> handlerFinish, ZipInputStream zis) {
		ZipEntry zipEntry;
		try {
			zipEntry = zis.getNextEntry();

			if (zipEntry != null) {
				entryHandler.entryDetected(zipEntry, hndlrSpi -> {
					try {
						if (hndlrSpi != null) {

							byte[] buffer = new byte[1024];
							if (!Files.exists(Paths.get(hndlrSpi.getParent()))) {
								Files.createDirectories(Paths.get(hndlrSpi.getParent()));
							}
							File newFile = new File(hndlrSpi.getParent(), hndlrSpi.getName());
							if (zipEntry.isDirectory()) {
								if (!newFile.isDirectory() && !newFile.mkdirs()) {
									throw new IOException("Failed to create directory " + newFile);
								}
							} else {
								File parent = newFile.getParentFile();
								if (!parent.isDirectory() && !parent.mkdirs()) {
									throw new IOException("Failed to create directory " + parent);
								}

								FileOutputStream fos = new FileOutputStream(newFile);
								int len;
								while ((len = zis.read(buffer)) > 0) {
									fos.write(buffer, 0, len);
								}
								fos.close();
							}
						}
						zis.closeEntry();
						handleZipEntrySpi(unzipTarget, entryHandler, handlerFinish, zis);
					} catch (Exception e) {
						e.printStackTrace();
					}

				});
			} else {
				zis.close();
				handlerFinish.handle(null);
			}

		} catch (IOException e1) {
			e1.printStackTrace();
			handlerFinish.handle(null);
		}

	}

}
