package com.approok.web.http;

/** Compatibility name for {@link AppRookHttpResponseEncoder} throughout AppRook 1.x. */
public final class WiLabsHttpResponseEncoder extends AppRookHttpResponseEncoder {
    /**
     * Creates an encoder with the original 1.x constructor signature.
     *
     * @param decoder the request decoder on the same channel
     */
    public WiLabsHttpResponseEncoder(WiLabsHttpRequestDecoder decoder) {
        super(decoder);
    }
}
