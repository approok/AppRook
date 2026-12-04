package com.approok.cache;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Encodes keys for partition selection. Equal keys must produce identical bytes
 * across nodes and restarts. Change the strategy identifier when the encoding changes.
 */
public interface PartitionKeyStrategy {
    /** Identifies the built-in encoding for strings, primitive wrappers, UUIDs and exact decimal/integer types. */
    String BUILT_IN_ID = "builtin-v1";

    /** {@return the versioned strategy identifier} */
    String id();

    /**
     * Encodes a non-null key; the bytes are used for routing and are separate from the stored key.
     * @param key key to encode
     * @return non-null stable bytes
     */
    byte[] encode(Object key);

    /** {@return the built-in strategy for immutable scalar Java keys} */
    static PartitionKeyStrategy builtIn() {
        return BuiltInPartitionKeyStrategy.INSTANCE;
    }
}

enum BuiltInPartitionKeyStrategy implements PartitionKeyStrategy {
    INSTANCE;

    private static final Set<Class<?>> KEY_TYPES = Set.of(String.class, UUID.class, Boolean.class,
            Character.class, Byte.class, Short.class, Integer.class, Long.class, Float.class,
            Double.class, BigInteger.class, BigDecimal.class);

    @Override
    public String id() {
        return PartitionKeyStrategy.BUILT_IN_ID;
    }

    @Override
    public byte[] encode(Object key) {
        Class<?> type = Objects.requireNonNull(key, "key").getClass();
        if (!KEY_TYPES.contains(type))
            throw new IllegalArgumentException("A partition key strategy is required for " + type.getName());
        return (type.getName() + ":" + key).getBytes(StandardCharsets.UTF_8);
    }
}
