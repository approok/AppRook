package com.approok.core.eventbus;


import com.approok.core.cluster.ClusterNode;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.type.AccessEntryType;

/** Applies event bus access rules to consumers and requests. */
public class EventBusSecurity {

	private EventBus eventBus;

	/**
	 * Creates an event bus security with the supplied event bus.
	 *
	 * @param eventBus event bus for this operation
	 */
	public EventBusSecurity(EventBus eventBus) {
		this.setEventBus(eventBus);
	}

	/**
	 * Returns whether the operation succeeded.
	 *
	 * @param nodeId node identifier
	 * @return whether the operation succeeded
	 */
	public boolean checkAccessPremission(String nodeId) {
		try {
			if (getEventBus() == null) {
				return false;
			}
			if (nodeId == null) {
				return false;
			}

			// Secure default: deny unless explicitly allowed.
			if (getEventBus().getConfig() == null || getEventBus().getConfig().getAccessEntry() == null
					|| getEventBus().getConfig().getAccessEntry().getValues() == null) {
				// Allow self-loop calls when the sender is this node.
				try {
					if (getEventBus().getContext() != null && nodeId.equals(getEventBus().getContext().getId())) {
						return true;
					}
				} catch (Exception ignore) {
				}
				return false;
			}

			if (getEventBus().getCluster() == null) {
				return false;
			}

			ClusterNode node = getEventBus().getCluster().getNodeById(nodeId);
			if (node == null) {
				return false;
			}

			boolean isAccessGrant = false;

			for (AccessEntryValue entry : getEventBus().getConfig().getAccessEntry().getValues()) {
				if (entry == null || entry.getAccessEntryType() == null) {
					continue;
				}

				if (entry.getAccessEntryType() == AccessEntryType.ANY) {
					isAccessGrant = true;
				}

				if (entry.getAccessEntryType() == AccessEntryType.NODE_NAME) {
					String rule = entry.getNodeName();
					String nodeName = node.getName();
					String selfName = getEventBus().getContext() != null ? getEventBus().getContext().getName() : null;

					if (rule == null || nodeName == null) {
						// skip
					} else if (rule.equals("*")) {
						isAccessGrant = true;
					} else if (!rule.contains("*")) {
						isAccessGrant = rule.equals(nodeName) || (selfName != null && nodeName.equals(selfName));
					} else if (rule.startsWith("*") && rule.endsWith("*")) {
						String token = rule.substring(1, rule.length() - 1);
						isAccessGrant = nodeName.contains(token);
					} else if (rule.endsWith("*")) {
						String prefix = rule.substring(0, rule.length() - 1);
						isAccessGrant = nodeName.startsWith(prefix);
					} else if (rule.startsWith("*")) {
						String suffix = rule.substring(1);
						isAccessGrant = nodeName.endsWith(suffix);
					}
				}

				if (isAccessGrant) {
					break;
				}

			}

			return isAccessGrant;
		} catch (Exception e) {
			e.printStackTrace();
			return false;
		}

	}

	/** {@return the event bus} */
	public EventBus getEventBus() {
		return eventBus;
	}

	/**
	 * Sets the event bus.
	 *
	 * @param eventBus new event bus
	 */
	public void setEventBus(EventBus eventBus) {
		this.eventBus = eventBus;
	}

}