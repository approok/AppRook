package com.approok.cache;

import java.io.Serializable;
/** Carries the data used to synchronize a cache with another node. */
public class CacheSyncHolder implements Serializable {

	private static final long serialVersionUID = 423668396726603479L;
	
    /** Streamed snapshot. */
    private boolean streamedSnapshot;
    /** {@return whether streamed snapshot is set} */
    public boolean isStreamedSnapshot() { return streamedSnapshot; }
    /**
     * Sets the streamed snapshot.
     *
     * @param streamed new streamed snapshot
     */
    public void setStreamedSnapshot(boolean streamed) { streamedSnapshot = streamed; }

	/** Creates a cache sync holder with default field values. */
	public CacheSyncHolder() {
	}
	
	/** Cache info. */
	private final SerializableArrayList<String> cacheInfo = new SerializableArrayList<>();
	
	/** Entries. */
	private final SerializableArrayList<CacheMessage< ?>> entries = new SerializableArrayList<CacheMessage<?>>();

	/** {@return the cache info} */
	public SerializableArrayList<String> getCacheInfo() {
		return cacheInfo;
	}

	/** {@return the entries} */
	public SerializableArrayList<CacheMessage< ?>> getEntries() {
		return entries;
	}
}
