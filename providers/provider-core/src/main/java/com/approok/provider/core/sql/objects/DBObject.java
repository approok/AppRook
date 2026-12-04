package com.approok.provider.core.sql.objects;

import com.approok.provider.core.sql.types.DBObjectType;

/**
 * Common classification for JDBC metadata objects. Use the object type when processing mixed metadata.
 */
public interface DBObject {
	/**
	 * Returns the metadata category exposed by this object.
	 *
	 * @return category used by metadata consumers
	 */
	DBObjectType getType();
}
