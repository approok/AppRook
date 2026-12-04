/**
 * Filesystem operations using local paths. Callbacks for ordinary moves run on the
 * caller thread. Use a worker when blocking file IO would delay an event loop.
 * {@snippet :
 * import java.nio.file.Path;
 * import com.approok.provider.filesystem.LocalFileSystemProvider;
 *
 * static void move(LocalFileSystemProvider files, Path source, Path target) {
 *     files.move(source, target, false, true, outcome -> {
 *         if (outcome.succeeded()) System.out.println(outcome.result());
 *         else System.err.println(outcome.cause());
 *     });
 * }
 * }
 */
package com.approok.provider.filesystem;
