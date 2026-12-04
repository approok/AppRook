/**
 * Read and write bytes through {@link com.approok.core.buffer.Buffer}. Use indexed
 * access for offsets within the buffer and append methods to extend its written data.
 * The Netty backing buffer ties slices and wrapped instances to a reference count.
 * {@snippet :
 * import com.approok.core.buffer.Buffer;
 *
 * Buffer buffer = Buffer.buffer();
 * try {
 *     buffer.appendInt(42);
 *     int value = buffer.getInt(0);
 * } finally {
 *     buffer.release();
 * }
 * }
 */
package com.approok.core.buffer;
