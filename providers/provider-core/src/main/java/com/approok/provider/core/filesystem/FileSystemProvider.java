package com.approok.provider.core.filesystem;

import java.io.IOException;
import java.nio.file.Path;

import com.approok.core.Context;
import com.approok.provider.core.DataSourceProvider;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Filesystem operations exposed by a storage provider. Creation methods report IO
 * failure directly. Move methods report their result through the supplied callback.
 */
public abstract class FileSystemProvider implements DataSourceProvider {

	/** Creates a file system provider with default field values. */
	public FileSystemProvider() {
	}

	private Context context;

	/**
	 * Creates the specified file.
	 * @param path file path
	 * @throws IOException if creation fails
	 */
	public abstract void createFile(Path path) throws IOException;

	/**
	 * Creates the specified directory.
	 * @param path directory path
	 * @throws IOException if creation fails
	 */
	public abstract void createDir(Path path) throws IOException;

	/**
	 * Moves a stored object using the provider defaults.
	 * @param sourcePath current path
	 * @param targetPath destination path
	 * @param handler receives destination or failure
	 */
	public abstract void move(Path sourcePath, Path targetPath, Handler<AsyncResult<Path>> handler);

	/**
	 * Moves a source path to the destination according to the supplied replacement and directory options.
	 *
	 * @param sourcePath existing path to move
	 * @param targetPath destination path
	 * @param deleteAlreadyExists whether an existing destination can be removed
	 * @param createTargetDirIfNotExists whether to create missing destination directories
	 * @param handler callback for the result or a filesystem failure
	 */
	public abstract void move(Path sourcePath, Path targetPath, boolean deleteAlreadyExists,
			boolean createTargetDirIfNotExists, Handler<AsyncResult<Path>> handler);

	/**
	 * Runs the filesystem move using the provider's path and I/O handling.
	 *
	 * @param sourcePath existing path to move
	 * @param targetPath destination path
	 * @param deleteAlreadyExists whether an existing destination can be removed
	 * @param createTargetDirIfNotExists whether to create missing destination directories
	 * @param handler callback for the result or a filesystem failure
	 */
	public abstract void moveWaitOSIO(Path sourcePath, Path targetPath, boolean deleteAlreadyExists,
			boolean createTargetDirIfNotExists, Handler<AsyncResult<Path>> handler);
	
	/**
	 * Moves a source path to the destination with the supplied replacement policy.
	 *
	 * @param sourcePath existing path to move
	 * @param targetPath destination path
	 * @param deleteAlreadyExists whether an existing destination can be removed
	 * @param handler callback for the result or a filesystem failure
	 */
	public abstract void move(Path sourcePath, Path targetPath, boolean deleteAlreadyExists,
			Handler<AsyncResult<Path>> handler);

	public Context getContext() {
		return context;
	}

	public void setContext(Context context) {
		this.context = context;

	}

}
