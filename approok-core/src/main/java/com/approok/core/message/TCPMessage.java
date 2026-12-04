package com.approok.core.message;

import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.socket.AbstractNetworkSocket;

/**
 * Concrete interaction envelope for the TCP transport. Choose a constructor for a new
 * body, an empty request, a failed result or a copy of an existing message.
 */
public class TCPMessage extends AbstractInteractMessage {

	private static final long serialVersionUID = 2408529759440161524L;

	/**
	 * Creates a TCP message from the supplied instance.
	 *
	 * @param other source instance
	 */
	public TCPMessage(TCPMessage other) {
		super(other);
	}

	/**
	 * Constructor with empty
	 */
	public TCPMessage() {
		super(Buffer.buffer());
	}

	/**
	 * Creates a message with a copy of the supplied bytes.
	 * @param buffer non-null body
	 */
	public TCPMessage(Buffer buffer) {
		super(buffer);
	}

	/**
	 * Creates a failed message with an empty body.
	 * @param cause reason for failure
	 */
	public TCPMessage(Throwable cause) {
		super(cause);
	}

	/**
	 * Decodes the JSON representation of an envelope.
	 * @param buffer buffer with JSON bytes
	 * @return the decoded envelope
	 */
	public static TCPMessage fromBuffer(Buffer buffer) {
		return Json.decodeValue(buffer, TCPMessage.class);
	}

	@Override
	public TCPMessage setPayload(Buffer payload) {
		return (TCPMessage) super.setPayload(payload);
	}

	@Override
	public TCPMessage copy() {
		return new TCPMessage(this);
	}

	@Override
	public AbstractInteractMessage setSocket(AbstractNetworkSocket<AbstractInteractMessage> socket) {
		return (TCPMessage) super.setSocket(socket);
	}

	@Override
	public TCPMessage setNodeId(String nodeId) {
		return (TCPMessage) super.setNodeId(nodeId);
	}

	@Override
	public ClusterNode getNode(Context context) {
		return null;
	}

	@Override
	public TCPMessage setCode(int code) {
		return (TCPMessage) super.setCode(code);
	}

}
