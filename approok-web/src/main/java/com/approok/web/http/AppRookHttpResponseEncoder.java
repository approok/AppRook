package com.approok.web.http;

import java.util.Queue;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseEncoder;

/** Pairs responses with decoded request methods, including locally generated errors. */
public class AppRookHttpResponseEncoder extends HttpResponseEncoder {
    private final Queue<HttpMethod> methods;

    /**
     * Creates an encoder before the first request on a connection.
     *
     * @param decoder the request decoder on the same channel
     */
    public AppRookHttpResponseEncoder(AppRookHttpRequestDecoder decoder) {
        methods = decoder.trackResponseMethods();
    }

    @Override
    protected boolean isContentAlwaysEmpty(HttpResponse response) {
        // Interim responses must not consume the request's method.
        HttpMethod method = response.status().code() < 200 ? methods.peek() : methods.poll();
        return HttpMethod.HEAD.equals(method) || super.isContentAlwaysEmpty(response);
    }
}
