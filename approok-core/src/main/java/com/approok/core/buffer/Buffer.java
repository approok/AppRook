package com.approok.core.buffer;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import io.netty.buffer.ByteBuf;
import org.apache.commons.lang3.SerializationException;
import org.apache.commons.lang3.SerializationUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;

/**
 * Reads and writes bytes through a mutable AppRook view of Netty storage. Use the factories to
 * allocate or wrap a buffer. The standard implementation shares the backing reference when
 * wrapping, slicing, or calling {@link #copy()} . Use {@link #getBuffer(int, int)} when you need
 * independent storage, and release each reference you own.
 */
public interface Buffer extends Serializable, Cloneable {

	/**
	 * Decodes the current data as a JSON object.
	 *
	 * @return decoded JSON object
	 */
	JsonObject toJsonObject();

	/**
	 * Decodes the current data as a JSON array.
	 *
	 * @return decoded JSON array
	 */
	JsonArray toJsonArray();

	/** {@return a newly allocated, empty buffer} */
	static Buffer buffer() {
		return new BufferImpl();
	}

	/**
	 * Wraps a Netty buffer without copying it or acquiring another reference.
	 * @param byteBuf backing buffer
	 * @return a wrapper sharing that buffer's ownership
	 */
	static Buffer buffer(ByteBuf byteBuf) {
		return new BufferImpl(byteBuf);
	}

	/**
	 * Copies a byte array into independent storage.
	 * @param bytes data to copy
	 * @return the newly allocated buffer
	 */
	static Buffer buffer(byte[] bytes) {
		return new BufferImpl(bytes);
	}

	/**
	 * Encodes text in the given character set.
	 * @param val text to encode
	 * @param charset character encoding
	 * @return a buffer containing the encoded bytes
	 */
	static Buffer buffer(String val, Charset charset) {
		return new BufferImpl(val, charset);
	}

	/**
	 * Encodes text in UTF-8.
	 * @param val text to encode
	 * @return a buffer containing the encoded bytes
	 */
	static Buffer buffer(String val) {
		return new BufferImpl(val);
	}

	/**
	 * Reads the rest of a stream into a new buffer. The caller closes the stream.
	 * @param stream open stream
	 * @return buffer containing the bytes read
	 * @throws IOException if the stream cannot be read
	 */
	static Buffer buffer(InputStream stream) throws IOException {
		return new BufferImpl(stream.readAllBytes());
	}

	/**
	 * Decreases the reference count by {@code 1} and deallocates this object if the
	 * reference count reaches at {@code 0}.
	 *
	 * @return {@code true} if and only if the reference count became {@code 0} and
	 *         this object has been deallocated
	 */
	public default boolean release() {
		return byteBuf().release();
	}

	/**
	 * Serializes a value with Java object serialization.
	 * @param object serializable value
	 * @return buffer containing the serialized bytes
	 * @throws SerializationException if serialization fails
	 */
	static Buffer buffer(Serializable object) throws SerializationException {
		return Buffer.buffer(SerializationUtils.serialize(object));
	}

	/**
	 * Writes a four-byte length followed by the readable bytes to the destination.
	 * @param buffer destination buffer
	 */
	public void writeToBuffer(Buffer buffer);

	/**
	 * Reads a four-byte length and the following payload into this wrapper. The offset
	 * returned can be used to continue decoding the source.
	 * @param pos first byte offset of the length prefix
	 * @param buffer encoded source
	 * @return byte offset just after the copied payload
	 */
	public int readFromBuffer(int pos, Buffer buffer);

	/**
	 * Reads a signed 8-bit integer.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 1-byte field lies outside the written data
	 */
	byte getByte(int pos);

	/**
	 * Reads an unsigned 8-bit integer.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 1-byte field lies outside the written data
	 */
	short getUnsignedByte(int pos);

	/**
	 * Reads a signed 32-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 4-byte field lies outside the written data
	 */
	int getInt(int pos);

	/**
	 * Reads a signed 32-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 4-byte field lies outside the written data
	 */
	int getIntLE(int pos);

	/**
	 * Reads an unsigned 32-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 4-byte field lies outside the written data
	 */
	long getUnsignedInt(int pos);

	/**
	 * Reads an unsigned 32-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 4-byte field lies outside the written data
	 */
	long getUnsignedIntLE(int pos);

	/**
	 * Reads a signed 64-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 8-byte field lies outside the written data
	 */
	long getLong(int pos);

	/**
	 * Reads a signed 64-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 8-byte field lies outside the written data
	 */
	long getLongLE(int pos);

	/**
	 * Reads an IEEE 754 double in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 8-byte field lies outside the written data
	 */
	double getDouble(int pos);

	/**
	 * Reads an IEEE 754 float in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 4-byte field lies outside the written data
	 */
	float getFloat(int pos);

	/**
	 * Reads a signed 16-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 2-byte field lies outside the written data
	 */
	short getShort(int pos);

	/**
	 * Reads a signed 16-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 2-byte field lies outside the written data
	 */
	short getShortLE(int pos);

	/**
	 * Reads an unsigned 16-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 2-byte field lies outside the written data
	 */
	int getUnsignedShort(int pos);

	/**
	 * Reads an unsigned 16-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 2-byte field lies outside the written data
	 */
	int getUnsignedShortLE(int pos);

	/**
	 * Reads a signed 24-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 3-byte field lies outside the written data
	 */
	int getMedium(int pos);

	/**
	 * Reads a signed 24-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 3-byte field lies outside the written data
	 */
	int getMediumLE(int pos);

	/**
	 * Reads an unsigned 24-bit integer in the backing buffer's byte order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 3-byte field lies outside the written data
	 */
	int getUnsignedMedium(int pos);

	/**
	 * Reads an unsigned 24-bit integer in little-endian order.
	 * @param pos zero-based offset of the first byte
	 * @return the decoded value
	 * @throws IndexOutOfBoundsException if the 3-byte field lies outside the written data
	 */
	int getUnsignedMediumLE(int pos);

	/** {@return an independent byte array from index zero through the last written byte} */

	byte[] getBytes();

	/**
	 * Copies an absolute byte range into a new array.
	 * @param start first offset, inclusive
	 * @param end final offset, exclusive
	 * @return independent bytes
	 * @throws IllegalArgumentException if the end precedes the start
	 * @throws IndexOutOfBoundsException if the range exceeds the backing buffer capacity
	 */

	byte[] getBytes(int start, int end);

	/**
	 * Copies written bytes to the start of an existing array.
	 * @param dst destination with enough space for {@link #length()} bytes
	 * @return this buffer
	 */

	Buffer getBytes(byte[] dst);

	/**
	 * Copies written bytes to the destination offset.
	 * @param dst destination array
	 * @param dstIndex first destination byte offset
	 * @return this buffer
	 */

	Buffer getBytes(byte[] dst, int dstIndex);

	/**
	 * Copies a byte range starting at index zero in the destination array.
	 * @param start first source offset, inclusive
	 * @param end final source offset, exclusive
	 * @param dst destination array
	 * @return this buffer
	 */

	Buffer getBytes(int start, int end, byte[] dst);

	/**
	 * Copies a byte range without changing the source reader index.
	 * @param start first source offset, inclusive
	 * @param end final source offset, exclusive
	 * @param dst destination array
	 * @param dstIndex first destination byte offset
	 * @return this buffer
	 */

	Buffer getBytes(int start, int end, byte[] dst, int dstIndex);

	/**
	 * Copies the requested bytes into independently owned storage.
	 * {@snippet :
	 * import com.approok.core.buffer.Buffer;
	 *
	 * static Buffer copyHeader(Buffer packet) {
	 *     return packet.getBuffer(0, Integer.BYTES);
	 * }
	 * }
	 * @param start first byte offset, inclusive
	 * @param end final byte offset, exclusive
	 * @return new buffer owned by the caller
	 */
	Buffer getBuffer(int start, int end);

	/**
	 * Decodes a byte range in the requested character set.
	 * @param start first byte offset, inclusive
	 * @param end final byte offset, exclusive
	 * @param enc character set name
	 * @return decoded text
	 */
	String getString(int start, int end, String enc);

	/**
	 * Decodes a byte range as UTF-8.
	 * @param start first byte offset, inclusive
	 * @param end final byte offset, exclusive
	 * @return decoded text
	 */
	String getString(int start, int end);

	/**
	 * Appends the source's readable bytes without changing the source reader index.
	 * @param buff source buffer created by the standard implementation
	 * @return this buffer
	 */

	Buffer appendBuffer(Buffer buff);

	/**
	 * Copies a source range to the end of the written data.
	 * @param buff source buffer created by the standard implementation
	 * @param offset start offset relative to the source reader index
	 * @param len number of bytes to copy
	 * @return this buffer
	 */

	Buffer appendBuffer(Buffer buff, int offset, int len);

	/**
	 * Appends an entire byte array.
	 * @param bytes source data
	 * @return this buffer
	 */

	Buffer appendBytes(byte[] bytes);

	/**
	 * Appends part of a byte array.
	 * @param bytes source data
	 * @param offset first source offset
	 * @param len bytes to copy
	 * @return this buffer
	 */

	Buffer appendBytes(byte[] bytes, int offset, int len);

	/**
	 * Appends one byte.
	 * @param b value to write
	 * @return this buffer
	 */

	Buffer appendByte(byte b);

	/**
	 * Appends one byte.
	 * @param b value whose low 8 bits are written
	 * @return this buffer
	 */

	Buffer appendUnsignedByte(short b);

	/**
	 * Appends 4 bytes in the backing buffer's byte order.
	 * @param i value to write
	 * @return this buffer
	 */

	Buffer appendInt(int i);

	/**
	 * Appends 4 bytes in little-endian order.
	 * @param i value to write
	 * @return this buffer
	 */

	Buffer appendIntLE(int i);

	/**
	 * Appends 4 bytes in the backing buffer's byte order.
	 * @param i value whose low 32 bits are written
	 * @return this buffer
	 */

	Buffer appendUnsignedInt(long i);

	/**
	 * Appends 4 bytes in little-endian order.
	 * @param i value whose low 32 bits are written
	 * @return this buffer
	 */

	Buffer appendUnsignedIntLE(long i);

	/**
	 * Appends 3 bytes in the backing buffer's byte order.
	 * @param i value whose low 24 bits are written
	 * @return this buffer
	 */

	Buffer appendMedium(int i);

	/**
	 * Appends 3 bytes in little-endian order.
	 * @param i value whose low 24 bits are written
	 * @return this buffer
	 */

	Buffer appendMediumLE(int i);

	/**
	 * Appends 8 bytes in the backing buffer's byte order.
	 * @param l value to write
	 * @return this buffer
	 */

	Buffer appendLong(long l);

	/**
	 * Appends 8 bytes in little-endian order.
	 * @param l value to write
	 * @return this buffer
	 */

	Buffer appendLongLE(long l);

	/**
	 * Appends 2 bytes in the backing buffer's byte order.
	 * @param s value to write
	 * @return this buffer
	 */

	Buffer appendShort(short s);

	/**
	 * Appends 2 bytes in little-endian order.
	 * @param s value to write
	 * @return this buffer
	 */

	Buffer appendShortLE(short s);

	/**
	 * Appends 2 bytes in the backing buffer's byte order.
	 * @param s value whose low 16 bits are written
	 * @return this buffer
	 */

	Buffer appendUnsignedShort(int s);

	/**
	 * Appends 2 bytes in little-endian order.
	 * @param s value whose low 16 bits are written
	 * @return this buffer
	 */

	Buffer appendUnsignedShortLE(int s);

	/**
	 * Appends 4 bytes in the backing buffer's byte order.
	 * @param f value to write
	 * @return this buffer
	 */

	Buffer appendFloat(float f);

	/**
	 * Appends 8 bytes in the backing buffer's byte order.
	 * @param d value to write
	 * @return this buffer
	 */

	Buffer appendDouble(double d);

	/**
	 * Appends bytes encoded with the selected character set.
	 * @param str text to append
	 * @param enc character set name
	 * @return this buffer
	 */

	Buffer appendString(String str, String enc);

	/**
	 * Appends UTF-8 bytes.
	 * @param str text to append
	 * @return this buffer
	 */

	Buffer appendString(String str);

	/**
	 * Writes one byte, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param b value to write
	 * @return this buffer
	 */

	Buffer setByte(int pos, byte b);

	/**
	 * Writes one byte, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param b value whose low 8 bits are written
	 * @return this buffer
	 */

	Buffer setUnsignedByte(int pos, short b);

	/**
	 * Writes 4 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value to write
	 * @return this buffer
	 */

	Buffer setInt(int pos, int i);

	/**
	 * Writes 4 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value to write
	 * @return this buffer
	 */

	Buffer setIntLE(int pos, int i);

	/**
	 * Writes 4 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value whose low 32 bits are written
	 * @return this buffer
	 */

	Buffer setUnsignedInt(int pos, long i);

	/**
	 * Writes 4 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value whose low 32 bits are written
	 * @return this buffer
	 */

	Buffer setUnsignedIntLE(int pos, long i);

	/**
	 * Writes 3 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value whose low 24 bits are written
	 * @return this buffer
	 */

	Buffer setMedium(int pos, int i);

	/**
	 * Writes 3 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param i value whose low 24 bits are written
	 * @return this buffer
	 */

	Buffer setMediumLE(int pos, int i);

	/**
	 * Writes 8 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param l value to write
	 * @return this buffer
	 */

	Buffer setLong(int pos, long l);

	/**
	 * Writes 8 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param l value to write
	 * @return this buffer
	 */

	Buffer setLongLE(int pos, long l);

	/**
	 * Writes 8 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param d value to write
	 * @return this buffer
	 */

	Buffer setDouble(int pos, double d);

	/**
	 * Writes 4 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param f value to write
	 * @return this buffer
	 */

	Buffer setFloat(int pos, float f);

	/**
	 * Writes 2 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param s value to write
	 * @return this buffer
	 */

	Buffer setShort(int pos, short s);

	/**
	 * Writes 2 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param s value to write
	 * @return this buffer
	 */

	Buffer setShortLE(int pos, short s);

	/**
	 * Writes 2 bytes in the backing buffer's byte order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param s value whose low 16 bits are written
	 * @return this buffer
	 */

	Buffer setUnsignedShort(int pos, int s);

	/**
	 * Writes 2 bytes in little-endian order, extending the written length when needed.
	 * @param pos zero-based destination byte offset
	 * @param s value whose low 16 bits are written
	 * @return this buffer
	 */

	Buffer setUnsignedShortLE(int pos, int s);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the bytes represented
	 * by the {@code Buffer b}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param b source buffer
	 * @return this buffer
	 */

	Buffer setBuffer(int pos, Buffer b);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the bytes represented
	 * by the {@code Buffer b} on the given {@code offset} and {@code len}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param b source buffer
	 * @param offset byte offset in the source
	 * @param len number of elements or bytes to process
	 * @return this buffer
	 */

	Buffer setBuffer(int pos, Buffer b, int offset, int len);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the bytes represented
	 * by the {@code ByteBuffer b}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param b source buffer
	 * @return this buffer
	 */

	Buffer setBytes(int pos, ByteBuffer b);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the bytes represented
	 * by the {@code byte[] b}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param b source bytes
	 * @return this buffer
	 */

	Buffer setBytes(int pos, byte[] b);

	/**
	 * Sets the given number of bytes at position {@code pos} in the Buffer to the
	 * bytes represented by the {@code byte[] b}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param b source bytes
	 * @param offset byte offset in the source
	 * @param len number of elements or bytes to process
	 * @return this buffer
	 */

	Buffer setBytes(int pos, byte[] b, int offset, int len);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the value of
	 * {@code str} encoded in UTF-8.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param str text value
	 * @return this buffer
	 */

	Buffer setString(int pos, String str);

	/**
	 * Sets the bytes at position {@code pos} in the Buffer to the value of
	 * {@code str} encoded in encoding {@code enc}.
	 * <p>
	 * The buffer will expand as necessary to accommodate any value written.
	 *
	 * @param pos zero-based byte position in this buffer
	 * @param str text value
	 * @param enc character encoding to use
	 * @return this buffer
	 */

	Buffer setString(int pos, String str, String enc);

	/** {@return the written length in bytes, corresponding to the backing buffer's writer index} */
	int length();

	/**
	 * Creates another wrapper over the same backing buffer without acquiring another reference.
	 * Use {@link #getBuffer(int, int)} when a separately owned copy is needed.
	 * @return a wrapper sharing the backing buffer and its indices
	 */
	Buffer copy();

	/**
	 * Returns a shared view over the readable bytes with its own indices. The view shares
	 * the existing reference count.
	 * @return a view over the readable range
	 */
	Buffer slice();

	/**
	 * Views the requested range without copying or retaining it.
	 * @param start first byte offset, inclusive
	 * @param end final byte offset, exclusive
	 * @return a shared view with independent indices
	 */
	Buffer slice(int start, int end);

	/**
	 * Exposes the contents through a duplicate with independent indices. The duplicate
	 * shares the original lifetime and can be wrapped as unreleasable.
	 * @return a borrowed Netty view
	 */
	ByteBuf getByteBuf();

	/**
	 * Appends the transport end marker to this buffer.
	 * @return the backing Netty buffer containing the framed bytes
	 */
	public ByteBuf toComBuff();

	/** {@return the backing Netty buffer itself, with shared indices and ownership} */
	ByteBuf byteBuf();

	/**
	 * Deserialize the buffer to {@link Boolean}
	 * 
	 * @return the deserialized boolean
	 * 
	 * @throws NullPointerException   if {@code #byteBuf()} is {@code null}
	 * @throws SerializationException (runtime) if the serialization fails
	 */
	public default boolean toBoolean() {

		return SerializationUtils.deserialize(getBytes());
	}

	/**
	 * Deserialize the buffer to {@link Integer}
	 * 
	 * @return the deserialized Integer
	 * 
	 * @throws NullPointerException   if {@code #byteBuf()} is {@code null}
	 * @throws SerializationException (runtime) if the serialization fails
	 */
	public default Integer toInteger() {
		return SerializationUtils.deserialize(getBytes());
	}

	/**
	 * Deserialize the buffer to {@link Long}
	 * 
	 * @return the deserialized Long
	 * 
	 * @throws NullPointerException   if {@code #byteBuf()} is {@code null}
	 * @throws SerializationException (runtime) if the serialization fails
	 */
	public default Long toLong() {
		return SerializationUtils.deserialize(getBytes());
	}

	/**
	 * Deserialize the buffer to {@link Double}
	 * 
	 * @return the deserialized Double
	 * 
	 * @throws NullPointerException   if {@code #byteBuf()} is {@code null}
	 * @throws SerializationException (runtime) if the serialization fails
	 */
	public default Double toDouble() {
		return SerializationUtils.deserialize(getBytes());
	}

}
