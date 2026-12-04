package com.approok.provider.core.filesystem;



import java.nio.file.Path;

import com.approok.provider.core.sql.types.SourceType;



/** Stores the filesystem source type and its root path for concrete providers. */
public abstract class FileSystemConnectionOptions {

	/** Creates a file system connection options with its default settings. */
	public FileSystemConnectionOptions() {
	}

	private SourceType sourceType;
	private Path path;

	/** {@return the source type} */
	public SourceType getSourceType() {
		return sourceType;
	}

	/**
	 * Sets the source type.
	 *
	 * @param sourceType new source type
	 * @return this file system connection options
	 */
	public FileSystemConnectionOptions setSourceType(SourceType sourceType) {
		this.sourceType = sourceType;
		return this;
	}

	/** {@return the path} */
	public Path getPath() {
		return path;
	}

	/**
	 * Sets the path.
	 *
	 * @param path new path
	 * @return this file system connection options
	 */
	public FileSystemConnectionOptions setPath(Path path) {
		this.path = path;
		return this;
	}

}
