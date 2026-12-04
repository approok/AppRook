package com.approok.core.doc;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Shares one string instance per distinct field name across documents. Lookups are safe
 * from concurrent callers. A pool holds its strings strongly for its lifetime, so scope it
 * to a dataset with a bounded set of expected field names.
 */
public final class KeyPool {

    /** Creates a key pool before keys are loaded. */
    public KeyPool() {
    }

    private final ConcurrentHashMap<String, String> pool = new ConcurrentHashMap<>();

    /**
     * Returns the first instance retained for equal text within this pool.
     * @param s field name, or null to pass through
     * @return the canonical string, or null
     */
    public String canonical(String s) {
        if (s == null) {
            return null;
        }
        String existing = pool.putIfAbsent(s, s);
        return existing != null ? existing : s;
    }

    /** {@return the number of distinct strings currently retained} */
    public int size() {
        return pool.size();
    }
}