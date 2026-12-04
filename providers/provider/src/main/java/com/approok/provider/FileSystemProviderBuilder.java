package com.approok.provider;

import com.approok.core.Context;
import com.approok.provider.core.filesystem.FileSystemConnectionOptions;
import com.approok.provider.core.filesystem.FileSystemProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.filesystem.LocalFileSystemProvider;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/** Assembles a local filesystem provider from its root and runtime context. */
public class FileSystemProviderBuilder implements DataSourceProviderBuilder<FileSystemProvider> {

	/** Creates a file system provider builder with no entries supplied. */
	public FileSystemProviderBuilder() {
	}

	private Context context;
	private ConnectionType connectionType;
	private FileSystemConnectionOptions fileSystemConnectionOptions;

	/**
	 * Constructs and configures the filesystem provider on the calling thread.
	 * @param handler receives the build outcome
	 * @throws IllegalArgumentException if the selected connection type is unsupported
	 */
	@Override
	public void build(Handler<AsyncResult<FileSystemProvider>> handler) {

		FileSystemProvider provider = null;
		switch (getConnectionType()) {
		case LocalFileSystem: {
			try {
				provider = new LocalFileSystemProvider();
				((LocalFileSystemProvider) provider).setDefaultPath(getFileSystemConnectionOptions().getPath());

			} catch (Exception e) {
				handler.handle(Future.failedFuture(e));
			}
			break;
		}
		default:
			throw new IllegalArgumentException("Unexpected value: " + getConnectionType());
		}

		provider.setContext(getContext());
		handler.handle(Future.succeededFuture(provider));

	}

	@Override
	public ConnectionType getConnectionType() {
		return connectionType;
	}

	@Override
	public FileSystemProviderBuilder setConnectionType(ConnectionType connectionType) {
		this.connectionType = connectionType;
		return this;
	}

	@Override
	public Context getContext() {
		return context;
	}

	@Override
	public FileSystemProviderBuilder setContext(Context context) {
		this.context = context;
		return this;
	}

	/** {@return the file system connection options} */
	public FileSystemConnectionOptions getFileSystemConnectionOptions() {
		return fileSystemConnectionOptions;
	}

	/**
	 * Sets the root options to apply at build time.
	 * @param fileSystemConnectionOptions filesystem settings
	 * @return this builder
	 */
	public FileSystemProviderBuilder setFileSystemConnectionOptions(
			FileSystemConnectionOptions fileSystemConnectionOptions) {
		this.fileSystemConnectionOptions = fileSystemConnectionOptions;
		return this;
	}

}
