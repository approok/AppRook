package com.approok.cache;

import java.util.List;
import java.util.Map.Entry;

import org.apache.commons.lang3.SerializationUtils;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.type.TcpMessageCode;

/**
 * Carries a cache operation or response through the cluster transport.
 *
 * @param <V> the value type
 */
public class CacheMessage<V> extends AbstractInteractMessage {

	private static final long serialVersionUID = -3250857996864339006L;
	/** Identifier of the primary node. */
	private String primaryNodeId;
	/** Registered cache name. */
	private String cacheName;
	/** Cache type. */
	private Class<? super WiCache<V>> cacheType;
	/** Value. */
	private Object value;
	/** Key. */
	private Object key;
	// Retained for reading older outbox records; new copies carry only the JSON payload.
	/** Query. */
	private CacheQuery query;
	/** Query result. */
	private List<Entry<Object, Object>> queryResult;
	/** Replication stream. */
	private String replicationStream;
    /** Replication sequence. */
    private long replicationSequence;
    /** Replication snapshot clear. */
    private boolean replicationSnapshotClear;
    /** Durable replication. */
    private boolean durableReplication;
    /** Durable receipt. */
    private boolean durableReceipt;
    /** Primary term. */
    private long primaryTerm;
    /** Primary identity. */
    private String primaryIdentity;
    /** Leadership. */
    private String leadership;

	/**
	 * Creates a cache message from the supplied instance.
	 *
	 * @param other source instance
	 */
	public CacheMessage(CacheMessage<V> other) {
		super(other);
		this.primaryNodeId = other.primaryNodeId;
		this.cacheName = other.cacheName;
		this.cacheType = other.cacheType;
		this.value = other.value;
		this.key = other.key;
		// Query expressions travel as JSON, not as a Java-serialized object graph.
		// Freeze the predicate for transport/outbox copies, but preserve reply payloads.
		if (hasQueryPayload() && other.query != null) {
			Buffer payload = Json.encodeToBuffer(other.query);
			try { setPayload(payload); }
			finally { payload.release(); }
		}
		this.queryResult = other.queryResult;
		this.replicationStream = other.replicationStream;
        this.replicationSequence = other.replicationSequence;
        this.replicationSnapshotClear = other.replicationSnapshotClear;
        this.durableReplication = other.durableReplication;
        this.durableReceipt = other.durableReceipt;
        this.primaryTerm = other.primaryTerm; this.primaryIdentity = other.primaryIdentity; this.leadership = other.leadership;
	}

	/** Creates a message whose operation, destination and payload can be assigned before sending. */
	public CacheMessage() {
		super(Buffer.buffer());
	}

    /** {@return whether replication snapshot clear is set} */
    public boolean isReplicationSnapshotClear() { return replicationSnapshotClear; }
    /** {@return the primary term} */
    public long getPrimaryTerm() { return primaryTerm; }
    /**
     * Sets the primary term.
     *
     * @param value new primary term
     */
    public void setPrimaryTerm(long value) { primaryTerm = value; }
    /** {@return the primary identity} */
    public String getPrimaryIdentity() { return primaryIdentity; }
    /**
     * Sets the primary identity.
     *
     * @param value new primary identity
     */
    public void setPrimaryIdentity(String value) { primaryIdentity = value; }
    /** {@return the leadership} */
    public String getLeadership() { return leadership; }
    /**
     * Sets the leadership.
     *
     * @param value new leadership
     */
    public void setLeadership(String value) { leadership = value; }
    /** {@return whether durable replication is set} */
    public boolean isDurableReplication() { return durableReplication; }
    /**
     * Sets the durable replication.
     *
     * @param value new durable replication
     */
    public void setDurableReplication(boolean value) { durableReplication = value; }
    /** {@return whether durable receipt is set} */
    public boolean isDurableReceipt() { return durableReceipt; }
    /**
     * Sets the durable receipt.
     *
     * @param value new durable receipt
     */
    public void setDurableReceipt(boolean value) { durableReceipt = value; }
    /**
     * Sets the replication snapshot clear.
     *
     * @param clear new replication snapshot clear
     */
    public void setReplicationSnapshotClear(boolean clear) { replicationSnapshotClear = clear; }
	/** {@return the replication stream} */
	public String getReplicationStream() { return replicationStream; }
	/**
	 * Sets the replication stream.
	 *
	 * @param stream new replication stream
	 */
	public void setReplicationStream(String stream) { replicationStream = stream; }
	/** {@return the replication sequence} */
	public long getReplicationSequence() { return replicationSequence; }
	/**
	 * Sets the replication sequence.
	 *
	 * @param sequence new replication sequence
	 */
	public void setReplicationSequence(long sequence) { replicationSequence = sequence; }

	/**
	 * Builds the message for one cache value identified by its key.
	 *
	 * @param <V> cached or stored value type
	 * @param wiCache cache supplying metadata for the message
	 * @param key entry key
	 * @param object entry value to send
	 * @return message carrying the cache name, key and encoded value
	 */
	public static <V> CacheMessage<V> from(WiCache<?> wiCache, Object key, Object object) {
		CacheMessage<V> cacheMessage = new CacheMessage<V>();
		cacheMessage.setCacheName(wiCache.getName());
		cacheMessage.setPrimaryNodeId(wiCache.getPrimaryNodeId());
		cacheMessage.setKey(key);
		cacheMessage.setValue((V) object);
		return cacheMessage;
	}

	/**
	 * Builds a message that identifies an entry without supplying a value.
	 *
	 * @param <V> cached or stored value type
	 * @param cache cache supplying the destination name
	 * @param key entry key
	 * @return message identifying the named cache and entry
	 */
	public static <V> CacheMessage<V> fromKey(CacheWrapper<V> cache, String key) {
		CacheMessage<V> cacheMessage = new CacheMessage<V>();
		cacheMessage.setCacheName(cache.getName());
		cacheMessage.setKey(key);
		return cacheMessage;
	}

	/**
	 * Builds a request carrying a cache selection expression.
	 *
	 * @param <V> cached or stored value type
	 * @param cache cache to query
	 * @param query query selecting entries
	 * @return query request message
	 */
	public static <V> CacheMessage<V> fromQuery(CacheWrapper<V> cache, CacheQuery query) {
		CacheMessage<V> cacheMessage = new CacheMessage<V>();
		cacheMessage.setCacheName(cache.getName());
		cacheMessage.setQuery(query == null ? CacheQuery.all() : query);
		return cacheMessage;
	}

	/** {@return the registered cache name} */
	public String getCacheName() {
		return cacheName;
	}

	/**
	 * Sets the registered cache name.
	 *
	 * @param cacheName registered cache name
	 */
	public void setCacheName(String cacheName) {
		this.cacheName = cacheName;
	}

	/** {@return the key} */
	public Object getKey() {
		return key;
	}

	/**
	 * Sets the key.
	 *
	 * @param key new key
	 * @return this cache message
	 */
	public CacheMessage<V> setKey(Object key) {
		this.key = key;
		return this;
	}

	/** {@return the identifier of the primary node} */
	public String getPrimaryNodeId() {
		return primaryNodeId;
	}

	/**
	 * Sets the identifier of the primary node.
	 *
	 * @param primaryNodeId new identifier of the primary node
	 * @return this cache message
	 */
	public CacheMessage<V> setPrimaryNodeId(String primaryNodeId) {
		this.primaryNodeId = primaryNodeId;
		return this;
	}

    // Check the separate operation streams before persisting a handoff in the local journal.
    Object handoffResponse() {
        if (value instanceof CachePrimaryHandoff.Batch batch) {
            if (TelemetryCacheWire.NAME.equals(cacheName)) {
                return TelemetryCacheWire.mapPending(batch, bytes -> {
                    CacheMessage<?> operation = handoffOperation(bytes);
                    operation.value = operation.getValue();
                    return SerializationUtils.serialize(operation);
                });
            }
            for (var pending : batch.pending()) {
                handoffOperation(pending.message());
            }
        }
        return value;
    }

    private CacheMessage<?> handoffOperation(byte[] bytes) {
        if (deserializeBody(bytes) instanceof CacheMessage<?> operation) return operation;
        throw new IllegalArgumentException("Expected a cache operation in the handoff");
    }

    @Override
    public Buffer serialize() {
        if (!TelemetryCacheWire.NAME.equals(cacheName)) return super.serialize();
        if (!TelemetryCacheWire.isBuiltInRecord(value) && !(value instanceof CachePrimaryHandoff.Batch)) {
            return super.serialize();
        }
        // Persisted queue and journal entries still use ordinary message copies.
        CacheMessage<V> transport = copy();
        transport.value = value instanceof CachePrimaryHandoff.Batch batch
                ? TelemetryCacheWire.mapPending(batch, CacheMessage::encodePending)
                : TelemetryCacheWire.encode(value);
        return Buffer.buffer(SerializationUtils.serialize(transport));
    }

    private static byte[] encodePending(byte[] bytes) {
        CacheMessage<?> operation = CacheJournalInput.deserialize(bytes);
        Buffer transport = operation.serialize();
        try {
            return transport.getBytes();
        } finally {
            transport.release();
        }
    }

	/** {@return the value} */
	@SuppressWarnings("unchecked")
	public V getValue() {
		return (V) (TelemetryCacheWire.NAME.equals(cacheName) ? TelemetryCacheWire.decode(value) : value);
	}

    Object valueForPut() {
        Object decoded = getValue();
        if (TelemetryCacheWire.NAME.equals(cacheName) && !(decoded instanceof WiTelemetryMessage)) {
            throw new IllegalArgumentException("Expected a telemetry cache record");
        }
        return decoded;
    }

	/**
	 * Sets the value.
	 *
	 * @param value new value
	 */
	public void setValue(V value) {
		this.value = value;
	}

	/** {@return the cache type} */
	public Class<? super WiCache<V>> getCacheType() {
		return cacheType;
	}

	/**
	 * Sets the cache type.
	 *
	 * @param cacheType new cache type
	 */
	public void setCacheType(Class<? super WiCache<V>> cacheType) {
		this.cacheType = cacheType;
	}

	@Override
	public ClusterNode getNode(Context context) {
		// TODO Auto-generated method stub
		return null;
	}

	@Override
	public CacheMessage<V> copy() {
		return new CacheMessage<>(this);
	}

	@SuppressWarnings("unchecked")
	@Override
	public CacheMessage<V> setCode(int code) {
		return (CacheMessage<V>) super.setCode(code);
	}

	/**
	 * Decodes the query carried by the message.
	 *
	 * @return decoded cache query
	 */
	public CacheQuery getQuery() {
		if (query == null && hasQueryPayload()) {
			Buffer payload = getPayload();
			try {
				if (payload != null && payload.length() > 0) query = Json.decodeValue(payload, CacheQuery.class);
			} finally { if (payload != null) payload.release(); }
		}
		return query;
	}

	private boolean hasQueryPayload() {
		return getCode() == TcpMessageCode.TCP_COM_CACHE_QUERY || getCode() == TcpMessageCode.TCP_COM_CACHE_REMOVE;
	}

	/**
	 * Sets the query.
	 *
	 * @param query new query
	 */
	public void setQuery(CacheQuery query) {
		this.query = query;
	}

	/** {@return the query result} */
	public List<Entry<Object, Object>> getQueryResult() {
		return queryResult;
	}

	/**
	 * Sets the query result.
	 *
	 * @param queryResult new query result
	 */
	public void setQueryResult(List<Entry<Object, Object>> queryResult) {
		this.queryResult = queryResult;
	}

}
