package com.approok.provider.core.objectstorage;

/**
 * Size and media type returned without transferring an object body.
 *
 * @param contentLength the declared content length in bytes
 * @param contentType the media type of the message body, when provided
 */
public record ObjectMetadata(long contentLength, String contentType) { }
