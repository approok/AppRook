package com.approok.core.buffer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Arguments;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.util.CharsetUtil;

import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Reference-counted implementation of {@link Buffer}. The wrapped Netty buffer carries
 * the read and write indices. Choose indexed reads to leave the read index in place.
 * See {@link Buffer#getBuffer(int, int)} for an independently owned copy.
 */
public class BufferImpl implements Buffer {

	private static final long serialVersionUID = -1936227185826441913L;

	/** Payload. */
	protected ByteBuf payload;

	/** Creates a buffer with default field values. */
	public BufferImpl() {
		payload = AppRookByteBufAllocator.DEFAULT.buffer();
	}

	/**
	 * Retains the supplied buffer reference in the wrapper without incrementing its reference count.
	 * @param byteBuf backing buffer
	 */
	public BufferImpl(ByteBuf byteBuf) {
		this.payload = byteBuf;

	}

	/**
	 * Copies the bytes into newly allocated heap storage.
	 * @param bytes source bytes
	 */
	public BufferImpl(byte[] bytes) {
		this(AppRookByteBufAllocator.DEFAULT.heapBuffer(bytes.length, Integer.MAX_VALUE).writeBytes(bytes));

	}

	/**
	 * Copies text bytes using the requested encoding.
	 * @param val text to encode
	 * @param charset text encoding
	 */
	public BufferImpl(String val, Charset charset) {
		this(val.getBytes(charset));
	}

	/**
	 * Copies the UTF-8 representation of the text into the buffer.
	 * @param val text to encode
	 */
	public BufferImpl(String val) {
		this(val.getBytes(CharsetUtil.UTF_8));
	}

	@Override
	public JsonObject toJsonObject() {
		return length()==0 ? null : new JsonObject(this);
	}

	@Override
	public JsonArray toJsonArray() {
		return new JsonArray(this);
	}

	public byte getByte(int pos) {
		checkUpperBound(pos, 1);
		return payload.getByte(pos);
	}

	public short getUnsignedByte(int pos) {
		checkUpperBound(pos, 1);
		return payload.getUnsignedByte(pos);
	}

	public int getInt(int pos) {
		checkUpperBound(pos, 4);
		return payload.getInt(pos);
	}

	public int getIntLE(int pos) {
		checkUpperBound(pos, 4);
		return payload.getIntLE(pos);
	}

	public long getUnsignedInt(int pos) {
		checkUpperBound(pos, 4);
		return payload.getUnsignedInt(pos);
	}

	public long getUnsignedIntLE(int pos) {
		checkUpperBound(pos, 4);
		return payload.getUnsignedIntLE(pos);
	}

	public long getLong(int pos) {
		checkUpperBound(pos, 8);
		return payload.getLong(pos);
	}

	public long getLongLE(int pos) {
		checkUpperBound(pos, 8);
		return payload.getLongLE(pos);
	}

	public double getDouble(int pos) {
		checkUpperBound(pos, 8);
		return payload.getDouble(pos);
	}

	public float getFloat(int pos) {
		checkUpperBound(pos, 4);
		return payload.getFloat(pos);
	}

	public short getShort(int pos) {
		checkUpperBound(pos, 2);
		return payload.getShort(pos);
	}

	public short getShortLE(int pos) {
		checkUpperBound(pos, 2);
		return payload.getShortLE(pos);
	}

	public int getUnsignedShort(int pos) {
		checkUpperBound(pos, 2);
		return payload.getUnsignedShort(pos);
	}

	public int getUnsignedShortLE(int pos) {
		checkUpperBound(pos, 2);
		return payload.getUnsignedShortLE(pos);
	}

	public int getMedium(int pos) {
		checkUpperBound(pos, 3);
		return payload.getMedium(pos);
	}

	public int getMediumLE(int pos) {
		checkUpperBound(pos, 3);
		return payload.getMediumLE(pos);
	}

	public int getUnsignedMedium(int pos) {
		checkUpperBound(pos, 3);
		return payload.getUnsignedMedium(pos);
	}

	public int getUnsignedMediumLE(int pos) {
		checkUpperBound(pos, 3);
		return payload.getUnsignedMediumLE(pos);
	}

	private void checkUpperBound(int index, int size) {
		int length = payload.writerIndex();
		if ((index | length - (index + size)) < 0) {
			throw new IndexOutOfBoundsException(index + " + " + size + " > " + length);
		}
	}

	public byte[] getBytes() {
		byte[] arr = new byte[payload.writerIndex()];
		payload.getBytes(0, arr);
		return arr;
	}

	public byte[] getBytes(int start, int end) {
		Arguments.check(end >= start, "end must be greater or equal than start");
		byte[] arr = new byte[end - start];
		payload.getBytes(start, arr, 0, end - start);
		return arr;
	}

	@Override
	public Buffer getBytes(byte[] dst) {
		return getBytes(dst, 0);
	}

	@Override
	public Buffer getBytes(byte[] dst, int dstIndex) {
		return getBytes(0, payload.writerIndex(), dst, dstIndex);
	}

	@Override
	public Buffer getBytes(int start, int end, byte[] dst) {
		return getBytes(start, end, dst, 0);
	}

	@Override
	public Buffer getBytes(int start, int end, byte[] dst, int dstIndex) {
		Arguments.check(end >= start, "end must be greater or equal than start");
		payload.getBytes(start, dst, dstIndex, end - start);
		return this;
	}

	public Buffer getBuffer(int start, int end) {
		return new BufferImpl(getBytes(start, end));
	}

	public String getString(int start, int end, String enc) {
		byte[] bytes = getBytes(start, end);
		Charset cs = Charset.forName(enc);
		return new String(bytes, cs);
	}

	public String getString(int start, int end) {
		byte[] bytes = getBytes(start, end);
		return new String(bytes, StandardCharsets.UTF_8);
	}

	public Buffer appendBuffer(Buffer buff) {
		BufferImpl impl = (BufferImpl) buff;
		ByteBuf byteBuf = impl.payload;
		payload.writeBytes(impl.payload, byteBuf.readerIndex(), impl.payload.readableBytes());
		return this;
	}

	public Buffer appendBuffer(Buffer buff, int offset, int len) {
		BufferImpl impl = (BufferImpl) buff;
		ByteBuf byteBuf = impl.payload;
		int from = byteBuf.readerIndex() + offset;
		payload.writeBytes(byteBuf, from, len);
		return this;
	}

	public Buffer appendBytes(byte[] bytes) {
		payload.writeBytes(bytes);
		return this;
	}

	public Buffer appendBytes(byte[] bytes, int offset, int len) {
		payload.writeBytes(bytes, offset, len);
		return this;
	}

	public Buffer appendByte(byte b) {
		payload.writeByte(b);
		return this;
	}

	public Buffer appendUnsignedByte(short b) {
		payload.writeByte(b);
		return this;
	}

	public Buffer appendInt(int i) {
		payload.writeInt(i);
		return this;
	}

	public Buffer appendIntLE(int i) {
		payload.writeIntLE(i);
		return this;
	}

	public Buffer appendUnsignedInt(long i) {
		payload.writeInt((int) i);
		return this;
	}

	public Buffer appendUnsignedIntLE(long i) {
		payload.writeIntLE((int) i);
		return this;
	}

	public Buffer appendMedium(int i) {
		payload.writeMedium(i);
		return this;
	}

	public Buffer appendMediumLE(int i) {
		payload.writeMediumLE(i);
		return this;
	}

	public Buffer appendLong(long l) {
		payload.writeLong(l);
		return this;
	}

	public Buffer appendLongLE(long l) {
		payload.writeLongLE(l);
		return this;
	}

	public Buffer appendShort(short s) {
		payload.writeShort(s);
		return this;
	}

	public Buffer appendShortLE(short s) {
		payload.writeShortLE(s);
		return this;
	}

	public Buffer appendUnsignedShort(int s) {
		payload.writeShort(s);
		return this;
	}

	public Buffer appendUnsignedShortLE(int s) {
		payload.writeShortLE(s);
		return this;
	}

	public Buffer appendFloat(float f) {
		payload.writeFloat(f);
		return this;
	}

	public Buffer appendDouble(double d) {
		payload.writeDouble(d);
		return this;
	}

	public Buffer appendString(String str, String enc) {
		return append(str, Charset.forName(Objects.requireNonNull(enc)));
	}

	public Buffer appendString(String str) {
		return append(str, CharsetUtil.UTF_8);
	}

	public Buffer setByte(int pos, byte b) {
		ensureLength(pos + 1);
		payload.setByte(pos, b);
		return this;
	}

	public Buffer setUnsignedByte(int pos, short b) {
		ensureLength(pos + 1);
		payload.setByte(pos, b);
		return this;
	}

	public Buffer setInt(int pos, int i) {
		ensureLength(pos + 4);
		payload.setInt(pos, i);
		return this;
	}

	public Buffer setIntLE(int pos, int i) {
		ensureLength(pos + 4);
		payload.setIntLE(pos, i);
		return this;
	}

	public Buffer setUnsignedInt(int pos, long i) {
		ensureLength(pos + 4);
		payload.setInt(pos, (int) i);
		return this;
	}

	public Buffer setUnsignedIntLE(int pos, long i) {
		ensureLength(pos + 4);
		payload.setIntLE(pos, (int) i);
		return this;
	}

	public Buffer setMedium(int pos, int i) {
		ensureLength(pos + 3);
		payload.setMedium(pos, i);
		return this;
	}

	public Buffer setMediumLE(int pos, int i) {
		ensureLength(pos + 3);
		payload.setMediumLE(pos, i);
		return this;
	}

	public Buffer setLong(int pos, long l) {
		ensureLength(pos + 8);
		payload.setLong(pos, l);
		return this;
	}

	public Buffer setLongLE(int pos, long l) {
		ensureLength(pos + 8);
		payload.setLongLE(pos, l);
		return this;
	}

	public Buffer setDouble(int pos, double d) {
		ensureLength(pos + 8);
		payload.setDouble(pos, d);
		return this;
	}

	public Buffer setFloat(int pos, float f) {
		ensureLength(pos + 4);
		payload.setFloat(pos, f);
		return this;
	}

	public Buffer setShort(int pos, short s) {
		ensureLength(pos + 2);
		payload.setShort(pos, s);
		return this;
	}

	public Buffer setShortLE(int pos, short s) {
		ensureLength(pos + 2);
		payload.setShortLE(pos, s);
		return this;
	}

	public Buffer setUnsignedShort(int pos, int s) {
		ensureLength(pos + 2);
		payload.setShort(pos, s);
		return this;
	}

	public Buffer setUnsignedShortLE(int pos, int s) {
		ensureLength(pos + 2);
		payload.setShortLE(pos, s);
		return this;
	}

	public Buffer setBuffer(int pos, Buffer buff) {
		ensureLength(pos + buff.length());
		BufferImpl impl = (BufferImpl) buff;
		ByteBuf byteBuf = impl.payload;
		payload.setBytes(pos, byteBuf, byteBuf.readerIndex(), byteBuf.readableBytes());
		return this;
	}

	public Buffer setBuffer(int pos, Buffer buffer, int offset, int len) {
		ensureLength(pos + len);
		BufferImpl impl = (BufferImpl) buffer;
		ByteBuf byteBuf = impl.payload;
		this.payload.setBytes(pos, byteBuf, byteBuf.readerIndex() + offset, len);
		return this;
	}

	public BufferImpl setBytes(int pos, ByteBuffer b) {
		ensureLength(pos + b.limit());
		payload.setBytes(pos, b);
		return this;
	}

	public Buffer setBytes(int pos, byte[] b) {
		ensureLength(pos + b.length);
		payload.setBytes(pos, b);
		return this;
	}

	public Buffer setBytes(int pos, byte[] b, int offset, int len) {
		ensureLength(pos + len);
		payload.setBytes(pos, b, offset, len);
		return this;
	}

	public Buffer setString(int pos, String str) {
		return setBytes(pos, str, CharsetUtil.UTF_8);
	}

	public Buffer setString(int pos, String str, String enc) {
		return setBytes(pos, str, Charset.forName(enc));
	}

	public int length() {
		return payload.writerIndex();
	}

	public Buffer copy() {
		return new BufferImpl(payload);
	}

	public Buffer slice() {
		return new BufferImpl(payload.slice());
	}

	public Buffer slice(int start, int end) {
		return new BufferImpl(payload.slice(start, end - start));
	}

	public ByteBuf byteBuf() {
		return payload;
	}

	@JsonIgnore
	public ByteBuf getByteBuf() {
		ByteBuf duplicate = payload.duplicate();
		if (payload.getClass() != WiLabsHeapByteBuf.class && payload.getClass() != WiLabsHeapByteBuf.class) {
			duplicate = Unpooled.unreleasableBuffer(duplicate);
		}
		return duplicate;
	}

	private Buffer append(String str, Charset charset) {
		byte[] bytes = str.getBytes(charset);
		ensureExpandableBy(bytes.length);
		payload.writeBytes(bytes);
		return this;
	}

	private Buffer setBytes(int pos, String str, Charset charset) {
		byte[] bytes = str.getBytes(charset);
		ensureLength(pos + bytes.length);
		payload.setBytes(pos, bytes);
		return this;
	}

	/**
	 * Ensure buffer length is at least the provided {@code newLength}.
	 */
	private void ensureLength(int newLength) {
		int capacity = payload.capacity();
		int over = newLength - capacity;
		int writerIndex = payload.writerIndex();
		if (over > 0) {
			int maxCapacity = payload.maxCapacity();
			if (capacity + over > maxCapacity) {
				setFullMaxCapacity(capacity + over);
			}
			payload.ensureWritable(newLength - writerIndex);
		}
		if (newLength > writerIndex) {
			payload.writerIndex(newLength);
		}
	}

	/**
	 * Make sure that the underlying buffer can be expanded by {@code amount} bytes.
	 */
	private void ensureExpandableBy(int amount) {
		int minMaxCapa = payload.writerIndex() + amount;
		if (minMaxCapa > payload.maxCapacity()) {
			setFullMaxCapacity(minMaxCapa);
		}
	}

	private void setFullMaxCapacity(int capacity) {
		ByteBuf tmp = payload.alloc().heapBuffer(capacity, Integer.MAX_VALUE);
		tmp.writeBytes(payload);
		payload = tmp;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o)
			return true;
		if (o == null || getClass() != o.getClass())
			return false;
		BufferImpl buffer1 = (BufferImpl) o;
		return Objects.equals(payload, buffer1.payload);
	}

	@Override
	public int hashCode() {
		return payload != null ? payload.hashCode() : 0;
	}

	@Override
	public void writeToBuffer(Buffer buff) {
		buff.appendInt(this.length());
		buff.appendBuffer(this);
	}

	@Override
	public int readFromBuffer(int pos, Buffer buffer) {
		int len = buffer.getInt(pos);
		BufferImpl impl = (BufferImpl) buffer.getBuffer(pos + 4, pos + 4 + len);
		this.payload = impl.getByteBuf();
		return pos + 4 + len;
	}

	@Override
	public String toString() {
		return payload.toString(CharsetUtil.UTF_8);
	}

	/**
	 * Formats this buffer for diagnostics.
	 *
	 * @param charset character encoding to use
	 * @return text representation of this buffer
	 */
	public String toString(Charset charset) {
		return payload.toString(charset);
	}

	@Override
	public ByteBuf toComBuff() {
		return this.appendBuffer(Buffer.buffer(TCPMessage.TCP_MESSAGE_INDICATOR)).byteBuf();
	}

}
