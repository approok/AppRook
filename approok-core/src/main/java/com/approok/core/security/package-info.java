/**
 * Serializable access criteria for AppRook services. Create entries with the
 * {@link com.approok.core.security.AccessEntry} factories and pass the list to a service.
 * The receiving service chooses which criteria to evaluate.
 * {@snippet :
 * import com.approok.core.security.AccessEntry;
 * import com.approok.core.security.AccessEntries;
 *
 * AccessEntries allowed = AccessEntry.hosts("localhost", "127.0.0.1");
 * String configuration = allowed.toJson();
 * }
 */
package com.approok.core.security;
