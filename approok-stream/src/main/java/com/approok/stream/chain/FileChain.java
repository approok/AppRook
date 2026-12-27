package com.approok.stream.chain;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonTypeName;
import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;
import com.approok.stream.provider.FileInputSource;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.type.ChainType;

/**
 * Transfer backed by an open file input source. Create it with {@link #create},
 * then close it when the transfer no longer needs the source file.
 */
@JsonTypeName("FileChain")
public class FileChain extends AbstractChain {

	private static final long serialVersionUID = 3313881955385498750L;
	/** File. */
	private String file;
	/** File name. */
	private String fileName;
	/** File type. */
	private String fileType;

	/** File input source. */
	@JsonIgnore
	private FileInputSource fileInputSource;

	/** Creates a file chain with default field values. */
	public FileChain() {
		super(null, null);
	}

	/**
	 * Creates a file chain with the supplied hosting AppRook context and output provider.
	 *
	 * @param context hosting AppRook context
	 * @param outputProvider output provider for this operation
	 */
	public FileChain(Context context, OutputProvider outputProvider) {
		super(context, outputProvider);
	}

	/**
	 * Opens the file, records its metadata, and sets its per-read byte size.
	 * @param context application runtime
	 * @param file readable source path
	 * @param outputProvider provider with compression settings and destinations
	 * @param bufferSize source chunk size in bytes
	 * @return chain owning the open file input source
	 * @throws IOException if opening or inspecting the file fails
	 * @throws IllegalArgumentException for an unsupported input path
	 * @throws SecurityException if file access is denied
	 * @throws FileNotFoundException the requested file cannot be opened
	 */
	public static FileChain create(Context context, Path file, OutputProvider outputProvider, int bufferSize)
			throws IllegalArgumentException, FileNotFoundException, SecurityException, IOException {
		try {
			FileChain chain = new FileChain(context, outputProvider);
			chain.setFile(file.toString());
			chain.setBufferSize(bufferSize);
			chain.setId(AppRookUUID.timeBasedUUID().toString());
			chain.setFileName(file.getFileName().toString());
			chain.setChainSize(file.toFile().length());
			chain.setFileType(Files.probeContentType(file));
			FileInputSource fileInputSource = FileInputSource.from(chain);
			chain.fileInputSource = fileInputSource;

			return chain;
		} catch (IllegalArgumentException | SecurityException | IOException e) {
			throw e;
		}
	}

	@Override
	public ChainLink nextChainLink() {
		try {
			long start = fileInputSource.inputPosition();
			if (start == 0) start = Math.max(0, fileInputSource.getReadOffset());
			if (fileInputSource.readNextBuffer()) {
				setComplated(fileInputSource.inputReadComplated());
				setPosition(fileInputSource.inputPosition());
				Buffer payload = fileInputSource.buffer();
				try {
					ChainLink link = createLink(payload);
					link.recordSourceStart(start);
					return link;
				} finally {
					payload.release();
				}
			}
			rememberReadFailure(fileInputSource.lastReadFailure());
			return null;
		} catch (Exception e) {
			rememberReadFailure(e);
			return null;
		}

	}

	@Override
	public JsonObject toJson() {
		JsonObject jsonObject = super.toJson();
		jsonObject.put("file", file);
		jsonObject.put("fileName", fileName);
		jsonObject.put("fileType", fileType);
		return jsonObject;
	}

	/**
	 * Decodes metadata without opening the input file.
	 * @param json serialized transfer metadata
	 * @return the metadata-backed chain
	 */
	public static FileChain fromJson(JsonObject json) {
		return Json.decodeValue(json.encode(), FileChain.class);
	}

	/**
	 * Sets the file input source.
	 *
	 * @param fileInputSource new file input source
	 */
	@JsonIgnore
	public void setFileInputStreamProvider(FileInputSource fileInputSource) {
		this.fileInputSource = fileInputSource;
		resetSourceClosure();
	}

	/** {@return the file input source} */
	@JsonIgnore
	public FileInputSource getFileInputSource() {
		return fileInputSource;
	}

	/** {@return the file name} */
	public String getFileName() {
		return fileName;
	}

	/**
	 * Sets the file name.
	 *
	 * @param fileName new file name
	 */
	public void setFileName(String fileName) {
		this.fileName = fileName;
	}

	/** {@return the file type} */
	public String getFileType() {
		return fileType;
	}

	/**
	 * Sets the file type.
	 *
	 * @param fileType new file type
	 */
	public void setFileType(String fileType) {
		this.fileType = fileType;
	}

	@Override
	public ChainType getType() {
		return ChainType.FILE;
	}

	/** {@return the file} */
	public Path getFile() {
		return Paths.get(file);
	}

	/**
	 * Sets the file.
	 *
	 * @param file new file
	 */
	public void setFile(String file) {
		this.file = file;
	}

	@Override
	public void close() {
		if (fileInputSource != null) closeSource(fileInputSource::close);
	}

}
