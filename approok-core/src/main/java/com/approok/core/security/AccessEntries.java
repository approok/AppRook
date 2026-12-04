package com.approok.core.security;

import java.util.ArrayList;
import java.util.List;

/**
 * Mutable list of access criteria to configure before publishing to a checking service.
 * The inherited list methods and {@link #getValues()} all operate on the same list.
 */
public class AccessEntries extends ArrayList<AccessEntryValue> implements AccessEntry {

	/** Creates a collection of endpoint access rules. */
	public AccessEntries() {
	}

	@Override
	public List<AccessEntryValue> getValues() {
		return this;
	}

	/**
	 * Appends a host criterion for the supplied string. For a subnet criterion, create the
	 * list with {@link AccessEntry#subNet(String)} or add {@link AccessEntryValue#subNet(String)}.
	 * @param subNet text used as the host criterion
	 * @return this list
	 */
	public AccessEntries addSubNet(String subNet) {
		getValues().add(AccessEntryValue.host(subNet));
		return this;
	}
	
	public AccessEntries addHost(String host) {
		getValues().add(AccessEntryValue.host(host));
		return this;
	}
	
	/**
	 * Adds the supplied hosts to this access entries.
	 *
	 * @param host host for this operation
	 * @return this access entries
	 */
	public AccessEntries addHosts(String[] host) {
		
		for (int i = 0; i < host.length; i++) {
			getValues().add(AccessEntryValue.host(host[i]));
		}
		
		return this;
	}

	public AccessEntries addNodeName(String nodeName) {
		getValues().add(AccessEntryValue.nodeName(nodeName));
		return this;
	}


	
	
	/**
	 * 
	 */
	private static final long serialVersionUID = -7001685746042482782L;


}
