package com.approok.web.http;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;

/** Allows sequential keep-alive and closes on a second request before the first final response. */
final class HttpRequestOverlapGuard extends ChannelDuplexHandler {
    private boolean awaitingResponse;
    private boolean writingFinalResponse;
    private boolean closing;

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (closing || !context.channel().isActive()) {
            ReferenceCountUtil.release(message);
            return;
        }
        if (message instanceof HttpRequest) {
            if (awaitingResponse) {
                closing = true;
                ReferenceCountUtil.release(message);
                context.close();
                return;
            }
            awaitingResponse = true;
        }
        context.fireChannelRead(message);
    }

    @Override
    public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
        if (message instanceof HttpResponse response && response.status().code() >= 200) {
            writingFinalResponse = true;
        }
        if (writingFinalResponse && message instanceof LastHttpContent) {
            writingFinalResponse = false;
            promise = promise.unvoid();
            promise.addListener(written -> {
                if (written.isSuccess()) awaitingResponse = false;
                else context.close();
            });
        }
        context.write(message, promise);
    }
}
