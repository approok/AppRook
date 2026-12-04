/**
 * Payload and outcome envelopes exchanged by AppRook services. Create a {@link
 * com.approok.core.message.TCPMessage} from an owned buffer, set the service operation
 * code and pass it to the transport. Constructing a message copies the payload bytes.
 * {@snippet :
 * import com.approok.core.buffer.Buffer;
 * import com.approok.core.message.TCPMessage;
 *
 * Buffer body = Buffer.buffer("ping");
 * TCPMessage message;
 * try {
 *     message = new TCPMessage(body).setCode(42);
 * } finally {
 *     body.release();
 * }
 * }
 */
package com.approok.core.message;
