package com.approok.core.message;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonEncodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;
import org.apache.commons.lang3.SerializationException;
import org.apache.commons.lang3.SerializationUtils;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.Serializable;

/**
 * Base message with an identifier, a monotonic creation reading and a byte-array body.
 * Constructors and setters accepting a {@link Buffer} copy the bytes. Buffers returned
 * by {@link #getPayload()} are independent allocations owned by the caller.
 * @author muharrem ugurelli
 */
public abstract class AbstractMessage implements Message, Serializable {

	private static final long serialVersionUID = 4480312801288761105L;
	/** Identifier. */
	private String id;
	/** Created time. */
	private long createdTime;
	/** Payload. */
	private byte[] payload;
	// Local to the receiving node. Never take an input policy from the wire.
	private transient ObjectInputFilter payloadFilter;

	private void readObject(ObjectInputStream input) throws IOException, ClassNotFoundException {
		input.defaultReadObject();
		payloadFilter = input.getObjectInputFilter();
	}

	/**
	 * Creates a message and copies the supplied bytes.
	 * @param payload non-null body buffer
	 */
	public AbstractMessage(Buffer payload) {
		this.payload = payload.getBytes();
		this.id = AppRookUUID.timeBasedUUID().toString();
		this.createdTime = System.nanoTime();
	}

	/**
	 * Creates a message from the supplied instance.
	 *
	 * @param other source instance
	 */
	public AbstractMessage(AbstractMessage other) {
		this.id = other.id;
		this.createdTime = other.createdTime;
		this.payload = other.payload;
		this.payloadFilter = other.payloadFilter;
	}

	/**
	 * Decodes the current data as a JSON object.
	 *
	 * @return decoded JSON object
	 * @throws JsonEncodeException the value cannot be encoded as JSON
	 */
	public JsonObject toJsonObject() throws JsonEncodeException {
		return new JsonObject(Json.encodeToBuffer(this)).put("payload", this.payload);
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	/**
	 * Serializes a message copy with Java object serialization.
	 * @return newly allocated buffer owned by the caller
	 */
	public Buffer serialize() {
		Buffer buff = Buffer.buffer(SerializationUtils.serialize(this.copy()));
		return buff;
	}

	/** {@return the resulting abstract message} */
	public abstract AbstractMessage copy();

	/**
	 * Reads an interaction message encoded with Java object serialization.
	 * @param buffer serialized message bytes
	 * @return the decoded message
	 */
	public static AbstractInteractMessage deserialize(Buffer buffer) {
		return SerializationUtils.deserialize(buffer.getBytes());
	}

	@Override
	public Buffer toBuffer() {
		return toJsonObject().toBuffer();
	}

	@Override
	public Buffer getPayload() {
		return payload == null ? null :Buffer.buffer(payload);
	}

    /** {@return the payload size in bytes, or zero for an absent or empty payload, without copying it} */
    public int payloadLength() { return payload == null ? 0 : payload.length; }
	
	/**
	 * Returns the deserialize payload.
	 *
	 * @param <T> type of the value handled by this API
	 * @return the deserialize payload
	 */
	public <T> T deserializePayload() {
		return deserializeBody(payload);
	}

	/**
	 * Applies the receiving stream's policy to an independently serialized part of this message.
	 * @param bytes content from the same message
	 * @param <T> expected value type
	 * @return the decoded value
	 */
	@SuppressWarnings("unchecked")
	protected final <T> T deserializeBody(byte[] bytes) {
		if (bytes == null) return null;
		if (payloadFilter == null) return SerializationUtils.deserialize(bytes);
		try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
			var current = input.getObjectInputFilter();
			if (current != payloadFilter) {
				input.setObjectInputFilter(current == null ? payloadFilter : ObjectInputFilter.merge(current, payloadFilter));
			}
			return (T) input.readObject();
		} catch (IOException | ClassNotFoundException failure) {
			throw new SerializationException(failure);
		}
	}
	

	@Override
	public String toString() {
		return new String(payload);
	}

	@Override
	public AbstractMessage setPayload(Buffer payload) {
		this.payload = payload == null ? null : payload.getBytes();
		return this;
	}

	/** {@return the creation reading, initialized from {@link System#nanoTime()}} */
	public long getCreatedTime() {
		return createdTime;
	}

	/**
	 * Sets the created time.
	 *
	 * @param createdTime new created time
	 */
	public void setCreatedTime(long createdTime) {
		this.createdTime = createdTime;
	}

}
