/**
 * Input sources, output targets, and output fan-out. The provider joins initialization,
 * write, and close results. Individual target operations can be deferred until joined.
 * {@snippet :
 * import java.nio.file.Path;
 * import com.approok.stream.provider.FileInputSource;
 *
 * static void read(Path file) throws Exception {
 *     var source = new FileInputSource(file, false);
 *     try {
 *         while (source.readNextBuffer()) {
 *             var chunk = source.buffer();
 *             try { System.out.println(chunk.length()); }
 *             finally { chunk.release(); }
 *         }
 *     } finally {
 *         source.close().onFailure(System.err::println);
 *     }
 * }
 * }
 */
package com.approok.stream.provider;
