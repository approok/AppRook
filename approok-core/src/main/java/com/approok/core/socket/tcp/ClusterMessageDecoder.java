package com.approok.core.socket.tcp;

import com.approok.cache.CacheMessage;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.MessageBodyType;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.io.Serializable;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Reads the existing Java-serialized cluster envelope without allowing arbitrary root objects. */
final class ClusterMessageDecoder {
    static final ClusterMessageDecoder LOOPBACK = new ClusterMessageDecoder(false, Set.of());

    private static final Set<Class<?>> ENVELOPE_TYPES = Set.of(
            TCPMessage.class, EventBusMessage.class, CacheMessage.class);
    private static final Set<Class<?>> FIELD_TYPES = Set.of(
            AbstractInteractMessage.class, AbstractMessage.class, AsyncMessageStatus.class, MessageBodyType.class,
            Object.class, String.class, Enum.class, Number.class, Boolean.class, Byte.class, Short.class,
            Integer.class, Long.class, Float.class, Double.class, Character.class, BigInteger.class, BigDecimal.class,
            Throwable.class, Exception.class, RuntimeException.class, IllegalArgumentException.class,
            IllegalStateException.class, UnsupportedOperationException.class, IOException.class, StackTraceElement.class);
    private static final Set<String> COLLECTION_TYPES = Set.of(
            "java.util.ArrayList", "java.util.LinkedList", "java.util.HashMap", "java.util.LinkedHashMap",
            "java.util.HashSet", "java.util.LinkedHashSet", "java.util.TreeMap", "java.util.TreeSet",
            "java.util.Map$Entry", "java.util.AbstractMap$SimpleEntry", "java.util.AbstractMap$SimpleImmutableEntry",
            "java.util.Collections$EmptyList", "java.util.Collections$EmptyMap", "java.util.Collections$EmptySet",
            "java.util.Collections$SingletonList", "java.util.Collections$SingletonMap", "java.util.Collections$SingletonSet",
            "java.util.CollSer", "java.util.ImmutableCollections$List12", "java.util.ImmutableCollections$ListN",
            "java.util.ImmutableCollections$Set12", "java.util.ImmutableCollections$SetN",
            "java.util.ImmutableCollections$Map1", "java.util.ImmutableCollections$MapN");
    private static final Set<String> CACHE_TYPES = Set.of(
            "com.approok.cache.CacheSyncHolder", "com.approok.cache.SerializableArrayList",
            "com.approok.cache.CachePrimaryHandoff$Source", "com.approok.cache.CachePrimaryHandoff$Announcement",
            "com.approok.cache.CachePrimaryHandoff$Request", "com.approok.cache.CachePrimaryHandoff$Batch",
            "com.approok.cache.CacheDurableStore$Pending",
            "com.approok.core.json.JsonObject", "com.approok.core.json.JsonArray",
            "com.approok.cache.WiCache", "com.approok.cache.Cache", "com.approok.cache.CacheWrapper",
            "com.approok.cache.QueueCache", "com.approok.cache.QueueEntry",
            "com.approok.cache.CacheEntryImpl", "com.approok.cache.AbstractCacheEntry",
            "com.approok.cache.query.expr.CacheQuery",
            "com.approok.cache.query.expr.CompareExpr", "com.approok.cache.query.expr.ExistsExpr",
            "com.approok.cache.query.expr.InExpr", "com.approok.cache.query.expr.IsNullExpr",
            "com.approok.cache.query.expr.LikeExpr", "com.approok.cache.query.expr.Literal",
            "com.approok.cache.query.expr.Literal$ValueType", "com.approok.cache.query.expr.LogicExpr",
            "com.approok.cache.query.expr.NotExpr", "com.approok.cache.query.expr.Operator",
            "com.approok.cache.query.expr.Q$PathOperand", "com.approok.cache.query.model.Aggregation",
            "com.approok.cache.query.model.AggregationOp", "com.approok.cache.query.model.OrderBy",
            "com.approok.cache.query.model.PathRef", "com.approok.cache.query.eval.ResultEntry",
            "com.approok.cache.query.eval.EvalResult",
            "com.approok.cache.query.aggregate.AggregateException$Code",
            "com.approok.cache.NoStoreNodeException", "com.approok.cache.snapshot.SnapshotException",
            "com.approok.cache.query.aggregate.AggregateException");

    private final boolean requireAuthentication;
    private final Map<String, Class<?>> additionalTypes;

    ClusterMessageDecoder(Set<String> additionalTypes) {
        this(true, additionalTypes);
    }

    ClusterMessageDecoder(boolean requireAuthentication, Set<String> additionalTypes) {
        this.requireAuthentication = requireAuthentication;
        var registered = new HashMap<String, Class<?>>();
        for (String name : Set.copyOf(additionalTypes)) {
            try {
                Class<?> type = Class.forName(name, false, ClusterMessageDecoder.class.getClassLoader());
                if (type.isArray() || Proxy.isProxyClass(type) || !Serializable.class.isAssignableFrom(type)) {
                    throw new IllegalArgumentException("Expected one serializable cluster class: " + name);
                }
                registered.put(name, type);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("Unknown cluster class: " + name, e);
            }
        }
        this.additionalTypes = Map.copyOf(registered);
    }

    boolean requiresAuthentication() {
        return requireAuthentication;
    }

    AbstractInteractMessage read(byte[] bytes) throws IOException, ClassNotFoundException {
        try (var input = new EnvelopeInput(bytes)) {
            int length = bytes.length;
            ObjectInputFilter envelopeFilter = info -> filter(info, length);
            ObjectInputFilter existingFilter = input.getObjectInputFilter();
            input.setObjectInputFilter(existingFilter == null
                    ? envelopeFilter : ObjectInputFilter.merge(existingFilter, envelopeFilter));
            if (input.readObject() instanceof AbstractInteractMessage message) return message;
            throw new InvalidClassException("Expected a cluster interaction message");
        }
    }

    private ObjectInputFilter.Status filter(ObjectInputFilter.FilterInfo info, int envelopeLength) {
        if (info.depth() > 64 || info.references() > 250_000) return ObjectInputFilter.Status.REJECTED;
        Class<?> type = info.serialClass();
        if (type == null) return ObjectInputFilter.Status.UNDECIDED;
        // A serialized array must at least have enough input to represent its elements.
        if (info.arrayLength() > envelopeLength) {
            return ObjectInputFilter.Status.REJECTED;
        }
        while (type.isArray()) type = type.getComponentType();
        return type.isPrimitive() || ENVELOPE_TYPES.contains(type) || FIELD_TYPES.contains(type)
                || COLLECTION_TYPES.contains(type.getName()) || CACHE_TYPES.contains(type.getName())
                || additionalTypes.get(type.getName()) == type
                ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
    }

    private final class EnvelopeInput extends ObjectInputStream {
        private boolean first = true;

        EnvelopeInput(byte[] bytes) throws IOException {
            super(new ByteArrayInputStream(bytes));
        }

        @Override
        protected Class<?> resolveClass(ObjectStreamClass descriptor) throws IOException, ClassNotFoundException {
            Class<?> type = additionalTypes.get(descriptor.getName());
            if (type == null) type = super.resolveClass(descriptor);
            if (first) {
                first = false;
                if (!AbstractInteractMessage.class.isAssignableFrom(type)
                        || (!ENVELOPE_TYPES.contains(type) && additionalTypes.get(type.getName()) != type)) {
                    throw new InvalidClassException("Unexpected cluster message envelope");
                }
            }
            return type;
        }

        @Override
        protected Class<?> resolveProxyClass(String[] interfaces) throws IOException, ClassNotFoundException {
            throw new InvalidClassException("Unexpected cluster proxy");
        }
    }
}
