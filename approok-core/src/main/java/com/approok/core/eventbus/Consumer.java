package com.approok.core.eventbus;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.message.TCPMessage;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.utils.Nodes;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Serializable description of an event bus subscription. */
public class Consumer implements Serializable {

	/** Creates an empty event bus consumer descriptor. */
	public Consumer() {
	}
	private static final long serialVersionUID = -3054237659644294816L;

	/** Identifier. */
	private String id;
	/** Topic. */
	private String topic;
	/** Node identifier. */
	private String nodeId;
	private transient volatile ConsumerTraffic traffic = new ConsumerTraffic();
	private transient ChannelDocument document;
	private transient boolean system;

	void system() { system = true; }

	boolean isSystem() { return system; }

	void setDocument(ChannelDocument document) {
		this.document = document;
	}

	/** {@return the documentation attached to this local registration} */
	public Optional<ChannelDocument> document() {
		return Optional.ofNullable(document);
	}

	void trackPerformance(PerformanceTrendCounters performance) {
		if (performance != null && performance.settings().eventBusEnabled()) {
			var resources = performance.resources();
			traffic = new ConsumerTraffic(System::nanoTime, performance, resources == null ? null : resources.registerConsumer(topic));
		}
	}

	void stopPerformance() {
		var current = traffic;
		if (current != null) current.stopPerformance();
	}

	ConsumerTraffic traffic() {
		var current = traffic;
		if (current == null) {
			synchronized (this) {
				if (traffic == null) traffic = new ConsumerTraffic();
				current = traffic;
			}
		}
		return current;
	}

	/**
	 * Creates a consumer from the supplied input.
	 *
	 * @param id identifier
	 * @param topic topic for this operation
	 * @param nodeId node identifier
	 * @return the resulting consumer
	 */
	public static Consumer create(String id, String topic, String nodeId) {
		Consumer consumer = new Consumer();
		consumer.setId(id);
		consumer.setTopic(topic);
		consumer.setNodeId(nodeId);
		return consumer;
	}

	/**
	 * Announce the consumer to remote nodes
	 *
	 * @param context context for this operation
	 * @param targetNodes if null announced to all remote nodes
	 * @param handler callback that receives the completion outcome
	 */
	public void announce(Context context, List<ClusterNode> targetNodes, Handler<AsyncResult<Void>> handler) {

		if (context.getAttributes().containsKey("isHttpDiscoveryServer")
				&& (Boolean) context.getAttributes().get("isHttpDiscoveryServer") == true) {
			context.cluster().getDiscoverySpi().getEventBusRegistryService().registerConsumer(topic, nodeId);
		}
		List<ClusterNode> nodes = targetNodes;
		if (targetNodes == null) {
			nodes = Nodes.getRemoteNodes(context);
		}

		Future[] consumerExplore = new Future[nodes.size()];
		for (int i = 0; i < nodes.size(); i++) {
			consumerExplore[i] = announceRemote(context, nodes.get(i));
		}

		List<ClusterNode> targets = new ArrayList<ClusterNode>();
		Futures.join(consumerExplore).onSuccess(h -> {
			targets.add((ClusterNode) h);
		}).onFailure(f -> {
			f.printStackTrace();
		}).onComplete(c -> {
			handler.handle(Future.succeededFuture());
		});

	}

	private Future announceRemote(Context context, ClusterNode node) {

		return Future.future(promise -> {
			try {
				TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_EVENT_BUS_CONSUMER_REGISTRED)
						.setPayload(Buffer.buffer(topic));
				context.cluster().getCommunicationSpi().send(node, message, null);
				promise.complete();
			} catch (Exception e) {
				promise.fail(e);
			}

		});
	}

	@Override
	public String toString() {
		return "[topic=" + topic + ", id=" + id + ", node=" + nodeId + "]";
	}

	/** {@return the topic} */
	public String getTopic() {
		return topic;
	}

	/**
	 * Sets the topic.
	 *
	 * @param topic new topic
	 */
	public void setTopic(String topic) {
		this.topic = topic;
	}

	/** {@return the node identifier} */
	public String getNodeId() {
		return nodeId;
	}

	/**
	 * Sets the node identifier.
	 *
	 * @param nodeId node identifier
	 */
	public void setNodeId(String nodeId) {
		this.nodeId = nodeId;
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 */
	public void setId(String id) {
		this.id = id;
	}

	@Override
	public boolean equals(Object obj) {
		if (obj instanceof Consumer) {
			return ((Consumer) obj).topic.equals(topic);
		}
		return false;
	}

}
