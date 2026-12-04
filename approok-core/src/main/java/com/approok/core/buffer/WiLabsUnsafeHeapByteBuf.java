package com.approok.core.buffer;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.UnpooledUnsafeHeapByteBuf;

import java.io.Serializable;

/**
 * WiLabs un-safe, un-pooled, un-releasable, un-pooled, un-instrumented, heap
 * ByteBuf implementation
 * 
 * @author muharrem ugurelli
 *
 */
final class WiLabsUnsafeHeapByteBuf extends UnpooledUnsafeHeapByteBuf implements Serializable {

	private static final long serialVersionUID = -4827190045138760392L;

	
	
	public WiLabsUnsafeHeapByteBuf() {
		super(AppRookByteBufAllocator.DEFAULT, 4, Integer.MAX_VALUE);
	}

	/**
	 * Allocates a heap buffer with the requested capacity range.
	 *
	 * @param alloc the allocator associated with the buffer
	 * @param initialCapacity the initial capacity in bytes
	 * @param maxCapacity the maximum capacity in bytes
	 */
	public WiLabsUnsafeHeapByteBuf(ByteBufAllocator alloc, int initialCapacity, int maxCapacity) {
		super(alloc, initialCapacity, maxCapacity);
	}

	@Override
	public ByteBuf retain(int increment) {
		return this;
	}

	@Override
	public ByteBuf retain() {
		return this;
	}

	@Override
	public ByteBuf touch() {
		return this;
	}

	@Override
	public ByteBuf touch(Object hint) {
		return this;
	}

	@Override
	public boolean release() {
		return false;
	}

	@Override
	public boolean release(int decrement) {
		return false;
	}
}
