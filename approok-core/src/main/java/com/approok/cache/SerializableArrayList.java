package com.approok.cache;

import java.io.Serializable;
import java.util.ArrayList;

/**
 * An array-backed list for serializable cache values.
 *
 * @param <T> the value type
 */
public class SerializableArrayList<T extends Serializable> extends ArrayList<T>
		implements SerializableCollection<T> {

	/** Creates an empty serializable list. */
	public SerializableArrayList() {
	}

	private static final long serialVersionUID = 1122407856347879685L;

}
