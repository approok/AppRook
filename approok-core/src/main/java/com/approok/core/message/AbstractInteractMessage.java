package com.approok.core.message;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.type.AsyncMessageStatus;
import io.netty.channel.ChannelFuture;

import java.io.Serializable;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.util.Objects;

/**
 * Message carrying service code, routing metadata, and reply state. Reply through a
 * received message with an associated socket. Reply methods update this envelope before
 * writing it, so keep concurrent replies on separate messages.
 * @author muharrem ugurelli
 */
public abstract class AbstractInteractMessage extends AbstractMessage {

	private static final long serialVersionUID = -7420351995498728339L;

	/** * Id of the creator or replier node */
	private String nodeId;
	/** Status. */
	private AsyncMessageStatus status = AsyncMessageStatus.CREATED;
	/** Cause. */
	private Throwable cause;
	/** Code. */
	private int code;
	/** Terminated. */
	private boolean terminated;
	/** Replied node. */
	private String repliedNode;

	/** Ignored in copying */
	private AbstractNetworkSocket<AbstractInteractMessage> socket;

	/**
	 * Creates an interact message from the supplied instance.
	 *
	 * @param other source instance
	 */
	public AbstractInteractMessage(AbstractInteractMessage other) {
		super(other);
		this.nodeId = other.nodeId;
		this.repliedNode=other.repliedNode;
		synchronized (other) {
			setOutcome(other.status, other.cause);
		}
		this.code = other.code;
		this.terminated = other.terminated;
	}

	/**
	 * Constructor with given {@link Buffer}
	 * 
	 * @param payload the initial message payload
	 */
	public AbstractInteractMessage(Buffer payload) {
		super(payload);
	}

	/**
	 * Failed Constructor with given {@link Throwable}
	 * 
	 * @param cause the failure to attach
	 */
	public AbstractInteractMessage(Throwable cause) {
		super(Buffer.buffer());
		setOutcome(AsyncMessageStatus.FAILED, cause);
	}

	/**
	 * Writes a reply using this message's socket. A synchronous write failure clears the
	 * termination flag so that the caller can attempt a failure reply.
	 * @param asyncMessageStatus outcome to send
	 * @param message reply payload, possibly null
	 * @param cause failure reason when reporting failure
	 * @param terminate whether to mark the interaction as terminated
	 * @return the Netty future for writing the reply
	 * @throws InteracMessageException if the message is already terminated
	 */
	public ChannelFuture reply(AsyncMessageStatus asyncMessageStatus, Buffer message, Throwable cause, boolean terminate) {
		if (isTerminated()) {
			throw new InteracMessageException();
		} else {
			try {
				setTerminated(terminate);
				setPayload(message);
				setOutcome(asyncMessageStatus, cause);
				setNodeId(nodeId);
				repliedNode(getSocket().getContext().getName());
				return getSocket().writeAndFlush(this.serialize().toComBuff());
			} catch (Exception e) {
				// This reply never made it onto the wire; allow a follow-up
				// replyFail instead of failing it with InteracMessageException.
				setTerminated(false);
				e.printStackTrace();
				throw e;
			}
		}
	}

	/**
	 * * Same as
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * but automatically terminated
	 * 
	 * 
	 * @param asyncMessageStatus Reply state as {@link AsyncMessageStatus}
	 * @param message            The {@link Buffer} as the body of the reply
	 *                           message, Can be null
	 * @param cause              Cause of the reply failure, if the status is
	 *                           {@link AsyncMessageStatus#FAILED} cannot be null
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replyAndTerminate(AsyncMessageStatus asyncMessageStatus, Buffer message, Throwable cause) {
		return reply(asyncMessageStatus, message, cause, true);
	}

	/**
	 * Reply to received message with the given parameters
	 * 
	 * @param asyncMessageStatus Reply state as {@link AsyncMessageStatus}
	 * @param message            The {@link Buffer} as the body of the reply
	 *                           message, Can be null
	 * @param cause              Cause of the reply failure, if the status is
	 *                           {@link AsyncMessageStatus#FAILED} cannot be null
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture reply(AsyncMessageStatus asyncMessageStatus, Buffer message, Throwable cause) {
		return reply(asyncMessageStatus, message, cause, false);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as a {@link Buffer} but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @param message message to process
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replySuccess(Buffer message) {
		return reply(AsyncMessageStatus.SUCCEEDED, message, null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as a {@link String} but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @param message message text
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replySuccess(String message) {
		return reply(AsyncMessageStatus.SUCCEEDED, Buffer.buffer(message), null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as an array of bytes but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 * 
	 * @param message must be implementation of {@link Serializable}
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replySuccess(byte[] message) {
		return reply(AsyncMessageStatus.SUCCEEDED, Buffer.buffer(message), null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as a {@link JsonObject} but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @param message message to process
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replySuccess(JsonObject message) {
		return reply(AsyncMessageStatus.SUCCEEDED, message.toBuffer(), null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as a {@link JsonArray} but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @param message message to process
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replySuccess(JsonArray message) {
		return reply(AsyncMessageStatus.SUCCEEDED, message.toBuffer(), null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given body as a {@link Object} but the state is
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @param message will serialize to {@link Buffer}
	 * @return {@link ChannelFuture}
	 * @throws Exception the operation reports an error
	 */
	public ChannelFuture replySuccess(Serializable message) throws Exception {
		return reply(AsyncMessageStatus.SUCCEEDED, Buffer.buffer(message), null);
	}
	
	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with  null body
	 * {@link AsyncMessageStatus#SUCCEEDED}
	 *
	 * @return {@link ChannelFuture}
	 * @throws Exception the operation reports an error
	 */
	public ChannelFuture replySuccess() throws Exception {
		return reply(AsyncMessageStatus.SUCCEEDED,null, null);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given cause as a {@link Throwable} but the state is
	 * {@link AsyncMessageStatus#FAILED}
	 *
	 * @param cause underlying failure
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replyFail(Throwable cause) {
		return reply(AsyncMessageStatus.FAILED, null, cause);
	}

	/**
	 * Same as the
	 * {@link AbstractInteractMessage#reply(AsyncMessageStatus, Buffer, Throwable)}
	 * method with the given cause as a {@link String} but the state is
	 * {@link AsyncMessageStatus#FAILED}
	 * 
	 * @param message the failure message
	 * @return {@link ChannelFuture}
	 */
	public ChannelFuture replyFail(String message) {
		return reply(AsyncMessageStatus.FAILED, null, new Throwable(message));
	}

	/** {@return the succeeded} */
	public boolean succeeded() {
		return getStatus() == AsyncMessageStatus.SUCCEEDED;

	}

	/** {@return the failed} */
	public boolean failed() {
		return getStatus() == AsyncMessageStatus.FAILED;
	}

	/** {@return whether this interact message is failed} */
	@JsonIgnore
	public boolean isFailed() {
		return failed();
	}

	/**
	 * Get the message is terminated
	 *
	 * @return whether terminated is set
	 */
	public boolean isTerminated() {
		return terminated;
	}

	/**
	 * Set message termination status
	 * <p>
	 * If the message is terminated cannot be reply
	 *
	 * @param terminated new terminated
	 */
	public void setTerminated(boolean terminated) {
		this.terminated = terminated;
	}

	/**
	 * Get the message code
	 *
	 * @return the code
	 */
	public int getCode() {
		return code;
	}

	/**
	 * Set the message code
	 *
	 * @param code new code
	 * @return for fluently coding
	 */
	public AbstractInteractMessage setCode(int code) {
		this.code = code;
		return this;
	}

	@Override
	public AbstractInteractMessage setPayload(Buffer payload) {
		return (AbstractInteractMessage) super.setPayload(payload);
	}

	/**
	 * Get socket of the message
	 *
	 * @return the socket
	 */
	public AbstractNetworkSocket<AbstractInteractMessage> getSocket() {
		return socket;
	}

	/**
	 * Set the socket
	 *
	 * @param socket new socket
	 * @return for fluently coding
	 */
	public AbstractInteractMessage setSocket(AbstractNetworkSocket<AbstractInteractMessage> socket) {
		this.socket = socket;
		return this;
	}

	/** {@return the status} */
	public synchronized AsyncMessageStatus getStatus() {
		return status;
	}

	/**
	 * Sets the status.
	 *
	 * @param messageStatus new status
	 * @return this interact message
	 */
	public synchronized AbstractInteractMessage setStatus(AsyncMessageStatus messageStatus) {
		setOutcome(Objects.requireNonNull(messageStatus, "status"),
				messageStatus == AsyncMessageStatus.FAILED ? cause : null);
		return this;
	}

	/** {@return the cause} */
	@JsonProperty("cause")
	public synchronized Throwable cause() {
		return cause;
	}

	/**
	 * A non-null cause always marks failure; null cannot erase an existing failure.
	 *
	 * @param cause new cause
	 * @return this interact message
	 */
	public synchronized AbstractInteractMessage setCause(Throwable cause) {
		setOutcome(status, cause == null && status == AsyncMessageStatus.FAILED ? this.cause : cause);
		return this;
	}

	/**
	 * Publishes status and cause together. A supplied cause implies failure. A failed
	 * status without a cause receives a default cause.
	 * @param status requested status, or null for the created state when there is no cause
	 * @param cause failure reason, possibly null
	 */
	protected final synchronized void setOutcome(AsyncMessageStatus status, Throwable cause) {
		if (cause != null || status == AsyncMessageStatus.FAILED) {
			this.status = AsyncMessageStatus.FAILED;
			this.cause = cause == null ? new Throwable("Message failed without a cause") : cause;
		} else {
			this.status = status == null ? AsyncMessageStatus.CREATED : status;
			this.cause = null;
		}
	}

	/**
	 * Reads the object.
	 *
	 * @param input input for this operation
	 * @throws IOException an I/O operation fails
	 * @throws ClassNotFoundException the requested class cannot be found
	 */
	private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
		input.defaultReadObject();
		setOutcome(status, cause);
	}

	/** {@return the node identifier} */
	public String getNodeId() {
		return nodeId;
	}

	/**
	 * Returns the node.
	 *
	 * @param context context for this operation
	 * @return the node
	 */
	public abstract ClusterNode getNode(Context context);

	/**
	 * Sets the node identifier.
	 *
	 * @param nodeId node identifier
	 * @return this interact message
	 */
	public AbstractInteractMessage setNodeId(String nodeId) {
		this.nodeId = nodeId;
		return this;
	}

	/** {@return the replied node} */
	public String repliedNode() {
		return repliedNode;
	}

	/**
	 * Sets the replied node.
	 *
	 * @param repliedNode replied node for this operation
	 */
	public void repliedNode(String repliedNode) {
		this.repliedNode = repliedNode;
	}

}
