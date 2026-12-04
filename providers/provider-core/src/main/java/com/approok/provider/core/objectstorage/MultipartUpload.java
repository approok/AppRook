package com.approok.provider.core.objectstorage;

import java.nio.file.Path;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/** One staged upload. Calls are processed in submission order by the owning provider. */
public interface MultipartUpload {
    /**
     * Uploads or replaces a numbered part. On S3, each part except the last needs at least 5 MiB.
     *
     * @param partNumber the upload part number
     * @param source the input to read
     * @param handler the callback to invoke for this operation
     */
    void uploadPart(int partNumber, Path source, Handler<AsyncResult<Void>> handler);

    /**
     * Publishes consecutive parts, starting at 1, in ascending order.
     *
     * @param handler the callback to invoke for this operation
     */
    void complete(Handler<AsyncResult<Void>> handler);

    /**
     * Discards uploaded parts. Aborting a finished upload has no effect.
     *
     * @param handler the callback to invoke for this operation
     */
    void abort(Handler<AsyncResult<Void>> handler);
}
