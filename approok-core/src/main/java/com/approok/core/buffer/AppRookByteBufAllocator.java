package com.approok.core.buffer;

import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.util.internal.PlatformDependent;

/**
 * Selects the heap buffer implementation for this runtime and delegates direct allocation to
 * Netty.
 */
public abstract class AppRookByteBufAllocator extends AbstractByteBufAllocator {

	/** Creates the allocator used to request AppRook buffers. */
	public AppRookByteBufAllocator() {
	}

	private static AppRookByteBufAllocator UNSAFE_ALLOC = new AppRookByteBufAllocator() {
		@Override
		protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
			return new WiLabsUnsafeHeapByteBuf(this, initialCapacity, maxCapacity);
		}
	};

	private static AppRookByteBufAllocator ALLOC = new AppRookByteBufAllocator() {
		@Override
		protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
			return new WiLabsHeapByteBuf(this, initialCapacity, maxCapacity);
		}

	};

	/** Default. */
	public static final AppRookByteBufAllocator DEFAULT = PlatformDependent.hasUnsafe() ? UNSAFE_ALLOC : ALLOC;

	@Override
	protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
		return UnpooledByteBufAllocator.DEFAULT.directBuffer(initialCapacity, maxCapacity);
	}

	@Override
	public boolean isDirectBufferPooled() {
		return false;
	}

}
