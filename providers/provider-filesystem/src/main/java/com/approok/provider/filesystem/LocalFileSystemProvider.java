package com.approok.provider.filesystem;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.approok.core.threading.AppRookRunnable;
import com.approok.provider.core.filesystem.FileSystemProvider;

import io.netty.channel.nio.NioEventLoopGroup;

import com.approok.core.WiRetry;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;

/**
 * Executes local filesystem operations using Java NIO. The move methods perform the
 * rename on the calling thread. {@link #moveWaitOSIO} additionally checks visibility
 * through the application context before reporting success.
 */
public class LocalFileSystemProvider extends FileSystemProvider {

	/** Creates a local file system provider with default field values. */
	public LocalFileSystemProvider() {
	}

	private Path defaultPath;

	@Override
	public void createFile(Path path) throws IOException {

		try {
			if (!Files.exists(path)) { 
				Files.createFile(path);
			}
		} catch (IOException e) {
			e.printStackTrace();
			throw e;
		}
	}

	@Override
	public void createDir(Path path) throws IOException {
		try {
			if (!Files.exists(path)) {
				Files.createDirectory(path);
			}
		} catch (IOException e) {
			e.printStackTrace();
			throw e;
		}

	}

	/**
	 * Writes all bytes to a local file on the calling thread. Creates the file if absent
	 * and truncates an existing file before writing. The parent directory must exist.
	 *
	 * @param path file to write
	 * @param contents bytes to store
	 * @throws IOException if the file cannot be created or written
	 */
	public void writeFile(Path path, byte[] contents) throws IOException {
		Files.write(path, contents);
	}

	/**
	 * Reads the entire file into a byte array on the calling thread.
	 *
	 * @param path file to read
	 * @return stored bytes in file order
	 * @throws IOException if the file cannot be opened or read
	 */
	public byte[] readFile(Path path) throws IOException {
		return Files.readAllBytes(path);
	}

	@Override
	public void move(Path sourcePath, Path targetPath, Handler<AsyncResult<Path>> handler) {
		try {
			if (Files.exists(sourcePath)) {
				Files.move(sourcePath, targetPath);
				handler.handle(Future.succeededFuture(targetPath));
			} else {
				handler.handle(Future.failedFuture("File or Directory not found!"));
			}
		} catch (IOException e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	@Override
	public void move(Path sourcePath, Path targetPath, boolean deleteAlreadyExists, Handler<AsyncResult<Path>> handler) {
		move(sourcePath, targetPath, deleteAlreadyExists, false, handler);
	}

	/**
	 * Moves the source and optionally creates missing target parent directories.
	 * @param sourcePath entry to move
	 * @param targetPath new entry path
	 * @param deleteAlreadyExists true to replace an existing target
	 * @param createTargetDirIfNotExists true to create missing parent directories
	 * @param handler receives the destination or error on the calling thread
	 */
	@Override
	public void move(Path sourcePath, Path targetPath, boolean deleteAlreadyExists, boolean createTargetDirIfNotExists, Handler<AsyncResult<Path>> handler) {
		AsyncResult<Path> result;
		try {
			result = Future.succeededFuture(movePath(sourcePath, targetPath, deleteAlreadyExists, createTargetDirIfNotExists));
		} catch (IOException | RuntimeException e) {
			result = Future.failedFuture(e);
		}
		handler.handle(result);
	}

	private static Path movePath(Path sourcePath, Path targetPath, boolean replaceExisting, boolean createParent) throws IOException {
		Path parent = targetPath.getParent();
		if (createParent && parent != null && !Files.exists(parent)) {
			Files.createDirectories(parent);
		}
		if (replaceExisting) {
			return Files.move(sourcePath, targetPath, StandardCopyOption.REPLACE_EXISTING);
		}
		return Files.move(sourcePath, targetPath);
	}

	/**
	 * Moves the entry, then uses the context to check target visibility. A failed visibility
	 * check can occur after the move has already happened.
	 * @param sourcePath entry to move
	 * @param targetPath destination path
	 * @param deleteAlreadyExists true to replace an existing target
	 * @param createTargetDirIfNotExists true to create missing parent directories
	 * @param handler result of the visibility check or the move failure
	 */
	@Override
	public void moveWaitOSIO(Path sourcePath, Path targetPath, boolean deleteAlreadyExists, boolean createTargetDirIfNotExists, Handler<AsyncResult<Path>> handler) {
		var visibility = Promise.<Path>promise();
		try {
			var context = Objects.requireNonNull(getContext(), "moveWaitOSIO requires a context");
			movePath(sourcePath, targetPath, deleteAlreadyExists, createTargetDirIfNotExists);
			context.retry(new WiRetry<Path>() {
				@Override
				public void run() {
					if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
						complete(targetPath);
					}
				}
			}, visibility::handle, 30, 500);
		} catch (IOException | RuntimeException e) {
			visibility.tryFail(e);
		}
		visibility.onComplete(handler);
	}

	/**
	 * Starts a background watcher for entry creation, modification and deletion.
	 * @param sourceDir directory to watch
	 * @param handler callback invoked by the watcher thread
	 */
	public void listen(Path sourceDir, Handler<WatchEvent> handler) {

		NioEventLoopGroup eventLoopGroup = new NioEventLoopGroup(1);
		eventLoopGroup.execute(new Runnable() {
			@Override
			public void run() {
				try {
					WatchService watchService = FileSystems.getDefault().newWatchService();
					watchService.poll(100, TimeUnit.MICROSECONDS);

					sourceDir.register(watchService, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
					generateEventListenner(sourceDir, watchService, handler);
				} catch (Exception e) {
					e.printStackTrace();
				}

			}
		});

	}

	/**
	 * Starts a watcher for each supplied directory.
	 * @param sourceDirs directories to watch
	 * @param handler callback invoked by the corresponding watcher thread
	 */
	public void listen(List<Path> sourceDirs, Handler<WatchEvent> handler) {

		NioEventLoopGroup eventLoopGroup = new NioEventLoopGroup(sourceDirs.size());

		for (Path path : sourceDirs) {
			eventLoopGroup.execute(new AppRookRunnable<Path>(path) {
				@Override
				public void run() {
					try {
						WatchService watchService = FileSystems.getDefault().newWatchService();
						watchService.poll(100, TimeUnit.MILLISECONDS);

						getData().register(watchService, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY, StandardWatchEventKinds.ENTRY_DELETE);
						generateEventListenner(path, watchService, handler);
					} catch (Exception e) {
						e.printStackTrace();
					}

				}
			});
		}

	}

	/**
	 * Dispatches watch events while waiting on the supplied watch service.
	 * @param path watched directory used to resolve event paths
	 * @param watchService registered watch service
	 * @param handler callback receiving each non-overflow event
	 */
	public void generateEventListenner(Path path, WatchService watchService, Handler<WatchEvent> handler) {

		try {
			WatchKey watchKey = watchService.take();

			for (java.nio.file.WatchEvent<?> event : watchKey.pollEvents()) {
				java.nio.file.WatchEvent.Kind<?> kind = event.kind();

				if (kind == StandardWatchEventKinds.OVERFLOW) {
					continue;
				}

				handler.handle(WatchEvent.from(path.resolve(event.context().toString()), event.kind().name()));

			}
			watchKey.reset();
			generateEventListenner(path, watchService, handler);

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Starts a watcher for the configured default path.
	 * @param handler callback invoked by the watcher thread
	 */
	public void listen(Handler<WatchEvent> handler) {

		listen(getDefaultPath(), handler);

	}

	/** {@return the default path} */
	public Path getDefaultPath() {
		return defaultPath;
	}

	/**
	 * Sets the default path.
	 *
	 * @param defaultPath new default path
	 */
	public void setDefaultPath(Path defaultPath) {
		this.defaultPath = defaultPath;
	}

}
