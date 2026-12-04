package com.approok.web.http;

import java.util.Queue;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseEncoder;

/** Pairs responses with decoded request methods, including locally generated errors. */
public final class WiLabsHttpResponseEncoder extends HttpResponseEncoder {
    private final Queue<HttpMethod> methods;

    /**
     * Creates a labs HTTP response encoder with the supplied decoder.
     *
     * @param decoder decoder for this operation
     */
    public WiLabsHttpResponseEncoder(WiLabsHttpRequestDecoder decoder) {
        methods = decoder.trackResponseMethods();
    }

    @Override protected boolean isContentAlwaysEmpty(HttpResponse response) {
        // Interim responses must not consume the request's method.
        HttpMethod method = response.status().code() < 200 ? methods.peek() : methods.poll();
        return HttpMethod.HEAD.equals(method) || super.isContentAlwaysEmpty(response);
    }
}
