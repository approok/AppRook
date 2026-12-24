package com.approok.core.eventbus;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.Context;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.InteracMessageException;
import com.approok.core.message.TCPMessage;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.MessageBodyType;
import com.approok.core.type.TcpMessageCode;
import io.netty.channel.ChannelFuture;
import org.apache.commons.lang3.SerializationUtils;

import java.io.Serializable;

/**
 * Topic-addressed request and reply envelope. Choose a constructor for the payload
 * format and set the topic before sending. Reply through the received envelope to reach
 * the original requester. Local reply handlers can run inline and receive this same object.
 * @author Muharrem Ugurelli
 */
public class EventBusMessage extends AbstractInteractMessage {

	private static final long serialVersionUID = -3941956934847602818L;

	/**
	 * Message topic
	 */
	private String topic;
	/**
	 * Trace header propagated with the message.
	 */
	private String traceparent;

	/** Body type. */
	private MessageBodyType bodyType;

	/** Local. */
	private boolean local;
	/** Older peers omit this flag. Such deliveries are measured when a terminal reply is observed. */
	private boolean oneWay;

	/** Ignored in copying */
	public Handler<EventBusMessage> localHandler;
	private transient volatile ConsumerTraffic.Delivery consumerDelivery;
	private transient SessionRoute sessionRoute;

	void bindSessionReply(SessionRoute route) {
		sessionRoute = route;
	}

	void observeDelivery(ConsumerTraffic.Delivery delivery) {
		consumerDelivery = delivery;
	}

	boolean isOneWay() { return oneWay; }
	void oneWay(boolean value) { oneWay = value; }

	/**
	 * Copies the request metadata and payload state. The copy has no bound reply socket or
	 * local reply handler.
	 * @param other source envelope
	 */
	public EventBusMessage(EventBusMessage other) {
		super(other);
		this.topic = other.topic;
		this.traceparent = other.traceparent;
		this.bodyType = other.bodyType;
		this.local = other.local;
		this.oneWay = other.oneWay;
	}

	/** {@return the propagation header in the message envelope, if present} */
	@JsonIgnore
	public String getTraceparent() {
		return traceparent;
	}

	/**
	 * Attaches a valid traceparent to the envelope without modifying its payload.
	 *
	 * @param traceparent the W3C trace context header
	 */
	public void setTraceparent(String traceparent) {
		this.traceparent = TraceContext.normalize(traceparent);
	}

	/**
	 * Creates an event bus message from the supplied instance.
	 *
	 * @param other source instance
	 */
	public EventBusMessage(TCPMessage other) {
		super(other);
	}

	/**
	 * Encodes JSON object text for the payload.
	 * @param messageBody JSON object to send
	 */
	public EventBusMessage(JsonObject messageBody) {
		super(messageBody.toBuffer());
		setBodyType(MessageBodyType.JSONOBJECT);
	}

	/**
	 * Encodes the string in UTF-8 for the payload.
	 * @param messageBody text to send
	 */
	public EventBusMessage(String messageBody) {
		super(Buffer.buffer(messageBody));
		setBodyType(MessageBodyType.STRING);
	}

	/**
	 * Creates an event bus message with the supplied cause.
	 *
	 * @param cause underlying failure
	 */
	public EventBusMessage(Throwable cause) {

		super(cause);
	}

	/**
	 * Creates an event bus message with the supplied message body.
	 *
	 * @param messageBody message body for this operation
	 */
	public EventBusMessage(byte[] messageBody) {
		super(Buffer.buffer(messageBody));
		setBodyType(MessageBodyType.BYTE_ARRAY);

	}

	/**
	 * Copies bytes from the supplied buffer.
	 * @param messageBody caller-owned payload buffer
	 */
	public EventBusMessage(Buffer messageBody) {
		super(messageBody);
		setBodyType(MessageBodyType.BUFFER);
	}

	/**
	 * Encodes the supplied value with Java object serialization.
	 * @param serializableObject serializable value to send
	 */
	public EventBusMessage(Serializable serializableObject) {
		super(Buffer.buffer(SerializationUtils.serialize(serializableObject)));
		setBodyType(MessageBodyType.OBJECT);
	}

	@Override
	public ChannelFuture reply(AsyncMessageStatus asyncMessageStatus, Buffer message, Throwable cause) {
		return reply(asyncMessageStatus, message, cause, true);
	}

	/**
	 * Sets the message outcome and sends the reply. Local delivery invokes the attached
	 * reply callback inline.
	 * @param status outcome status
	 * @param message optional reply payload
	 * @param cause failure reason for a failed reply
	 * @param terminate whether this reply completes the interaction
	 * @return Netty write future for a remote reply, or null for local delivery
	 * @throws InteracMessageException if the message has already terminated
	 */
	@Override
	public ChannelFuture reply(AsyncMessageStatus status, Buffer message, Throwable cause, boolean terminate) {
		if (isTerminated()) throw new InteracMessageException();
		setOutcome(status, cause);
		var delivery = consumerDelivery;
		if (delivery != null) delivery.observeReply(failed(), terminate);
		setCode(failed() ? TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL
				: TcpMessageCode.TCP_COM_EVENT_BUS_RESPONSE);
		if (sessionRoute != null) {
			return sessionRoute.reply(this, () -> super.reply(getStatus(), message, cause(), terminate));
		}
		if (!isLocal()) return super.reply(getStatus(), message, cause(), terminate);
		setPayload(message);
		setTerminated(terminate);
		if (localHandler != null) localHandler.handle(this);
		return null;
	}

	@Override
	public ChannelFuture replySuccess(Buffer response) {
		return reply(AsyncMessageStatus.SUCCEEDED, response, null);
	}

	@Override
	public ChannelFuture replySuccess(JsonObject response) {
		return replySuccess(response == null ? null : response.toBuffer());
	}

	@Override
	public ChannelFuture replyFail(Throwable cause) {
		return reply(AsyncMessageStatus.FAILED, null, cause);
	}

	@Override
	public ChannelFuture replyFail(String message) {
		return replyFail(new Throwable(message));
	}

	/**
	 * Creates an event bus message from the supplied buffer.
	 *
	 * @param buffer buffer for this operation
	 * @return the resulting event bus message
	 */
	public static EventBusMessage fromBuffer(Buffer buffer) {
		try {
			return SerializationUtils.deserialize(buffer.getBytes());
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	@Override
	public EventBusMessage copy() {
		return new EventBusMessage(this);
	}

	/** {@return a new caller-owned buffer containing the payload, or null if absent} */
	@JsonIgnore
	public Buffer getMessageBody() {
		return this.getPayload();
	}

	/**
	 * Decodes the body as JSON object text.
	 * @return the decoded object or null if the body is absent
	 * @throws com.approok.core.json.JsonDecodeException if parsing fails
	 */
	@JsonIgnore
	public JsonObject getBodyAsJsonObject() {
		return getMessageBody() == null ? null :new JsonObject(getMessageBody().toString());
	}

	/**
	 * Decodes the body as JSON array text.
	 * @return the decoded array or null if the body is absent
	 * @throws RuntimeException if parsing fails
	 */
	@JsonIgnore
	public JsonArray getBodyAsJsonArray() {
		return getMessageBody() == null ? null : new JsonArray(getMessageBody().toString());
	}

	/**
	 * Deserializes the body using Java object serialization.
	 * @param <T> the expected result type
	 * @return decoded object or null if the body is absent
	 * @throws org.apache.commons.lang3.SerializationException if deserialization fails
	 */
	@JsonIgnore
	public <T> T getBodyAsObject() {
		return getPayload() == null ? null : SerializationUtils.deserialize(getPayload().getBytes());
	}

	/** {@return the body type} */
	public MessageBodyType getBodyType() {
		return bodyType;
	}

	/**
	 * Sets the body type.
	 *
	 * @param bodyType new body type
	 */
	public void setBodyType(MessageBodyType bodyType) {
		this.bodyType = bodyType;
	}

	/** {@return the topic} */
	public String getTopic() {
		return topic;
	}

	/**
	 * Sets the address used for routing this envelope.
	 * @param topic destination address
	 * @return this envelope
	 */
	public EventBusMessage setTopic(String topic) {
		this.topic = topic;
		return this;
	}

	/** {@return whether this event bus message is local} */
	public boolean isLocal() {
		return local;
	}

	/**
	 * Sets the local.
	 *
	 * @param local new local
	 */
	public void setLocal(boolean local) {
		this.local = local;
	}

	@Override
	public EventBusMessage setStatus(AsyncMessageStatus messageStatus) {
		return (EventBusMessage) super.setStatus(messageStatus);
	}

	@Override
	public ClusterNode getNode(Context context) {
		return null;
	}

	@Override
	public EventBusMessage setCode(int code) {
		return (EventBusMessage) super.setCode(code);
	}

	@Override
	public EventBusMessage setPayload(Buffer payload) {
		return (EventBusMessage) super.setPayload(payload);
	}

	@Override
	public EventBusMessage setCause(Throwable cause) {
		return (EventBusMessage) super.setCause(cause);
	}

}
