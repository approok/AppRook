package com.approok.cache;

import java.io.Serializable;

/**
 * Contract for a collection of serializable cache values.
 *
 * @param <T> the value type
 */
public interface SerializableCollection<T extends Serializable> extends Serializable {

}
