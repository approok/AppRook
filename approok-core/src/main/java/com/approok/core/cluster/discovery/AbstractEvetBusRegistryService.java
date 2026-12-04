package com.approok.core.cluster.discovery;

import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.core.Context;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.ConsumerRecord;
import com.approok.core.utils.WiUUID;

/**
 * Keeps common subscription registry state for cluster discovery. Extend it to supply how registry
 * updates and lookups travel through your discovery transport.
 *
 * @author muhar
 */
public abstract class AbstractEvetBusRegistryService implements EventBusRegistryService {

	private final Context context;
	/** Random. */
	protected Random random = new Random();

	private final ConcurrentHashMap<String, ConsumerRecord> consumers;

	/**
	 * Creates an evet bus registry service with the supplied context.
	 *
	 * @param context context for this operation
	 */
	public AbstractEvetBusRegistryService(Context context) {
		this.context = context;
		this.consumers = new ConcurrentHashMap<String, ConsumerRecord>();
	}

	@Override
	public void initConsumers() {

	}

	@Override
	public List<ConsumerRecord> subscriptions() {
		return List.copyOf(consumers.values());
	}

	@Override
	public Optional<List<ConsumerRecord>> sampleSubscriptions(int limit) {
		return Optional.of(consumers.values().stream().limit(limit).toList());
	}

	@Override
	public String registerConsumer(String topic, String nodeId) {
		// Guard: ensure (topic,nodeId) is unique to prevent unbounded growth on repeated announce/reconnect.
		try {
			if (topic != null && nodeId != null) {
				boolean exists = consumers.entrySet().stream()
						.anyMatch(e -> nodeId.equals(e.getValue().nodeId()) && topic.equals(e.getValue().topic()));
				if (exists) {
					return null;
				}
			}
		} catch (Exception ignore) {
			// best-effort uniqueness
		}
		String id = WiUUID.timeBasedUUID().toString();
		consumers.put(id, new ConsumerRecord(topic, nodeId));
		return id;
	}

	@Override
	public boolean unregisterConsumer(String topic, String nodeId) {
		return consumers.entrySet()
				.removeIf(p -> p.getValue().nodeId().equals(nodeId) && p.getValue().topic().equals(topic));

	}

	@Override
	public void unregisterConsumer(String nodeId) {
		consumers.entrySet().removeIf(p -> p.getValue().nodeId().equals(nodeId));
	}

	@Override
	public List<ClusterNode> getAvailableNodes(String topic) {

		List<String> ids = consumers.entrySet().stream().filter(p -> p.getValue().topic().equals(topic))
				.map(m -> m.getValue().nodeId()).toList();

		return getContext().cluster().getAllNodes().stream().filter(p -> ids.contains(p.id())).toList();

	}

	@Override
	public ClusterNode selectNodes(String topic) {

		List<ClusterNode> targets = getAvailableNodes(topic);
		ClusterNode targetNode = targets.size() > 0 ? targets.get(random.nextInt(targets.size())) : null;
		return targetNode;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/** {@return the consumers} */
	public ConcurrentHashMap<String, ConsumerRecord> getConsumers() {
		return consumers;
	}

}
