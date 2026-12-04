package com.approok.core.socket;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;

import java.util.List;

/** Decoder that passes received byte buffers to the next stage. */
public class ByteBuffDecoder extends ByteToMessageDecoder {

	/** Creates a decoder for incoming byte buffers. */
	public ByteBuffDecoder() {
	}

	@Override
	protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {

		
	}

}
