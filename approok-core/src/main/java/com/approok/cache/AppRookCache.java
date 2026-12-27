package com.approok.cache;

/**
 * A named cache with the operations of {@link WiCache}. Both {@link Cache} and
 * {@link QueueCache} implement this interface. An ordinary cache stores values
 * of type {@code V}. A queue of items of type {@code T} stores {@code QueueEntry<T>}.
 * <p>
 * Use {@link Caching#cache(String)} or {@link Caching#queueCache(String)} when
 * the registered cache kind is known. {@link Caching#getCache(String)} still
 * returns {@code WiCache} because a custom implementation may implement only
 * that interface. Existing registration methods accept an {@code AppRookCache}
 * directly.
 *
 * @param <V> stored value type
 * @since 1.0.0
 */
public interface AppRookCache<V> extends WiCache<V> {
}
