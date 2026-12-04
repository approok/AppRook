package com.approok.provider.core.objectstorage;

import java.nio.file.Path;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.DataSourceProvider;

/**
 * Transfers files using keys relative to the configured bucket. Implement this interface to
 * support another object store and report each transfer outcome through its callback. A full or
 * closed provider can reject work on the calling thread.
 */
public interface ObjectStorageProvider extends DataSourceProvider {
    /**
     * Streams the source file into the object and acknowledges the server's reply.
     *
     * @param key the key to write, relative to the configured bucket
     * @param source the input to read
     * @param handler the callback to invoke for this operation
     */
    void put(String key, Path source, Handler<AsyncResult<Void>> handler);

    /**
     * Streams into a temporary file and replaces the destination after a successful download.
     *
     * @param key the key to download, relative to the configured bucket
     * @param destination the local path where the download is written
     * @param handler the callback to invoke for this operation
     */
    void get(String key, Path destination, Handler<AsyncResult<Void>> handler);

    /**
     * Returns the stored size and media type without downloading the object.
     *
     * @param key the key whose metadata to read
     * @param handler the callback to invoke for this operation
     */
    void head(String key, Handler<AsyncResult<ObjectMetadata>> handler);

    /**
     * Removes the object at the given key.
     *
     * @param key the key to remove
     * @param handler the callback to invoke for this operation
     */
    void delete(String key, Handler<AsyncResult<Void>> handler);

    /**
     * Starts a staged upload whose parts stay unpublished until completion.
     *
     * @param key the key to write in parts
     * @param handler the callback to invoke for this operation
     */
    void beginMultipartUpload(String key, Handler<AsyncResult<MultipartUpload>> handler);

    /**
     * Stops intake, drains accepted I/O and aborts known unfinished uploads.
     *
     * @param handler the callback to invoke for this operation
     */
    void close(Handler<AsyncResult<Void>> handler);
}
