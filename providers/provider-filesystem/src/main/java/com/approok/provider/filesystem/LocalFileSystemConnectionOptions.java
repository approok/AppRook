package com.approok.provider.filesystem;



import java.nio.file.Path;

import com.approok.provider.core.filesystem.FileSystemConnectionOptions;
import com.approok.provider.core.sql.types.SourceType;


/** Fluent configuration of the root path and source type for a local filesystem. */
public class LocalFileSystemConnectionOptions extends FileSystemConnectionOptions {

	/** Creates a local file system connection options with its default settings. */
	public LocalFileSystemConnectionOptions() {
	}

	@Override
	public LocalFileSystemConnectionOptions setPath(Path path) {
		return (LocalFileSystemConnectionOptions) super.setPath(path);
	}

	@Override
	public LocalFileSystemConnectionOptions setSourceType(SourceType sourceType) {
		return (LocalFileSystemConnectionOptions) super.setSourceType(sourceType);
	}

}
