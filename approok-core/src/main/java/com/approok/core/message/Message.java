package com.approok.core.message;

import com.approok.core.buffer.Buffer;

import java.io.Serializable;

/**
 * Payload contract for AppRook messages. Read or set the body through a buffer. Each
 * implementation defines how it stores and encodes the body.
 * @author muharrem ugurelli
 */
public interface Message extends Serializable{
	
	/** Legacy end-of-message delimiter for TCP framing. */
	public static final String TCP_MESSAGE_INDICATOR ="<EOM>";
	
	/** {@return the current body buffer, or null when absent} */
	public Buffer getPayload();

	/**
	 * Replaces the message body.
	 * @param buffer new body, possibly null
	 * @return this message
	 */
	public Message setPayload(Buffer buffer);
	
	/** {@return the message representation as a buffer} */
	public Buffer toBuffer();

}
