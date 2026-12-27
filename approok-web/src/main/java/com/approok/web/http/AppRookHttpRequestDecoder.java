package com.approok.web.http;

import java.util.ArrayDeque;
import java.util.Queue;

import com.approok.web.config.HttpServerConfig;

import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequestDecoder;
import io.netty.handler.codec.http.HttpVersion;

/**
 * Decodes AppRook HTTP requests using the listener's parsing limits. Pair each
 * decoder with an {@link AppRookHttpResponseEncoder} on the same channel.
 */
public class AppRookHttpRequestDecoder extends HttpRequestDecoder {
    private Queue<HttpMethod> responseMethods;

    /**
     * Creates a decoder for one connection.
     *
     * @param config HTTP server parsing limits
     */
    public AppRookHttpRequestDecoder(HttpServerConfig config) {
        super(config.getMaxInitialLineLength(), config.getMaxHeaderSize(), config.getMaxChunkSize(), true,
                config.getDecoderInitialBufferSize());
    }

    static void installCodecs(ChannelPipeline pipeline, HttpServerConfig config) {
        // The 1.x subclasses keep Netty lookups by either class name on the same pair.
        var decoder = new WiLabsHttpRequestDecoder(config);
        pipeline.addLast("requestDecoder", decoder);
        pipeline.addLast("responseEncoder", new WiLabsHttpResponseEncoder(decoder));
    }

    Queue<HttpMethod> trackResponseMethods() {
        if (responseMethods == null) responseMethods = new ArrayDeque<>();
        return responseMethods;
    }

    @Override
    protected HttpMessage createMessage(String[] initialLine) throws Exception {
        if (!initialLine[2].startsWith("HT")) {
            throw new Exception("Invalid HttpVersion");
        }
        HttpRequest request = new HttpRequest(HttpVersion.valueOf(initialLine[2]), HttpMethod.valueOf(initialLine[0]),
                initialLine[1], validateHeaders);
        if (responseMethods != null) responseMethods.add(request.method());
        return request;
    }
}
