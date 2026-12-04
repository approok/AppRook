package com.approok.core.security;

import com.approok.core.json.Json;

import java.io.Serializable;
import java.util.List;


/**
 * Supplies a list of access criteria and factories for common kinds. The list is consumed
 * by a service's authorization checks. Use {@link #subNet(String)} for an address range.
 */
public interface AccessEntry extends Serializable {

	/**
	 * Default host names
	 */
	public static final String DEFAULT_HTTP_ACCESS_ENTRIES_HOSTS = "localhost,127.0.0.1";

	/** {@return a new list containing the unrestricted access criterion} */
	static AccessEntries any() {
		AccessEntries accessEntries = new AccessEntries();
		accessEntries.add(AccessEntryValue.any());
		return accessEntries;
	}

	/**
	 * Creates a list with a subnet criterion.
	 * @param subNet address range in the syntax expected by the receiving service
	 * @return the new list
	 */
	static AccessEntries subNet(String subNet) {
		AccessEntries accessEntries = new AccessEntries();
		accessEntries.add(AccessEntryValue.subNet(subNet));
		return accessEntries;
	}

	/**
	 * Creates a list with one subnet criterion per range.
	 * @param subNets address ranges
	 * @return the new list
	 */
	static AccessEntries subNets(String... subNets) {
		AccessEntries accessEntries = new AccessEntries();
		for (int i = 0; i < subNets.length; i++) {
			accessEntries.add(AccessEntryValue.subNet(subNets[i]));
		}
		return accessEntries;
	}

	/**
	 * Creates a list with a host criterion.
	 * @param host host label or address
	 * @return the new list
	 */
	static AccessEntries host(String host) {
		AccessEntries accessEntries = new AccessEntries();
		accessEntries.add(AccessEntryValue.host(host));
		return accessEntries;
	}

	/**
	 * Creates a list with one criterion per supplied host.
	 * @param host host labels or addresses
	 * @return the new list
	 */
	static AccessEntries hosts(String... host) {
		AccessEntries accessEntries = new AccessEntries();
		for (int i = 0; i < host.length; i++) {
			accessEntries.add(AccessEntryValue.host(host[i]));
		}
		return accessEntries;
	}

	/**
	 * Creates a list with a node-name criterion.
	 * @param serviceName name matched by the receiving service
	 * @return the new list
	 */
	static AccessEntries nodeName(String serviceName) {
		AccessEntries accessEntries = new AccessEntries();
		accessEntries.add(AccessEntryValue.nodeName(serviceName));
		return accessEntries;
	}

	/** {@return the configured entries} */
	List<AccessEntryValue> getValues();

	/** {@return the entries encoded as a JSON array, or null if the entries are null} */
	default String toJson() {
		if (getValues() != null) {
			return Json.encode(getValues());
		}
		return null;
	}

	/**
	 * Adds the supplied host to this access entry.
	 *
	 * @param host host for this operation
	 * @return the add host result
	 */
	public AccessEntries addHost(String host);

	/**
	 * Adds the supplied node name to this access entry.
	 *
	 * @param serviceName service name for this operation
	 * @return the add node name result
	 */
	public AccessEntries addNodeName(String serviceName);

}
