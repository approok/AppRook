package com.approok.web.socket;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.core.Context;
import com.approok.core.async.Handler;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;

/**
 * Bridges WebSocket clients and the AppRook event bus. Use the manager associated with the server after deployment. It retains topic lists and client channel records.
 */
public class WebSocketManager {

	private final Context context;

	private final Map<Integer, WebSocketClient> clients;
	private final Map<String, List<Integer>> consumres;

	/**
	 * Creates an initially empty bridge for the application's WebSocket pipeline.
	 *
	 * @param context runtime context providing the event bus
	 */
	public WebSocketManager(Context context) {
		this.context = context;
		this.consumres = new ConcurrentHashMap<String, List<Integer>>();
		this.clients = new ConcurrentHashMap<Integer, WebSocketClient>();
	}

	/**
	 * Registers a server event bus consumer and initializes the topic's client list.
	 *
	 * @param topic event bus topic
	 * @param handler server-side message handler
	 */
	public void createWebSocketConsumer(String topic, Handler<EventBusMessage> handler) {

		getContext().eventBus().consumer(topic, handler);
		getConsumres().put(topic, new ArrayList<>());
		

	}

	/**
	 * Registers the consumrer with this WebSocket manager.
	 *
	 * @param topic topic for this operation
	 * @param client client for this operation
	 * @throws Exception the operation reports an error
	 */
	public void registerConsumrer(String topic, int client) throws Exception {

		List<Integer> topicClients = consumres.get(topic);
		if (topicClients == null) {
			topicClients = new ArrayList<>();
			topicClients.add(client);
		} else {

			List<Integer> consumer = consumres.get(topic);

			if (consumer != null && consumer.contains(client)) {
				throw new Exception("Socket Client is already registered as consumer for the event :" + topic);
			}
		}
		getContext().eventBus().consumer(topic, clientHandler);
		getConsumres().put(topic, topicClients);
	}

	/**
	 * Routes a request to the event bus and writes a successful reply to the existing client channel.
	 *
	 * @param client registered client identifier
	 * @param topic server event topic
	 * @param body request body
	 * @throws Exception if the topic has not been initialized
	 */
	public void request(int client, String topic, JsonObject body) throws Exception {

		if (consumres.get(topic) == null) {
			throw new Exception("Server event not found for :" + topic);
		}

		getContext().eventBus().request(topic, body, req -> {

			if (req.succeeded()) {
				getClients().get(client).getChannelHandlerContext()
						.writeAndFlush(new TextWebSocketFrame(req.getMessageBody().toString()));
			}

		});

	}
	
	/**
	 * Publishes a JSON body on the topic and key combination used by the bridge.
	 *
	 * @param topic base topic
	 * @param key topic suffix
	 * @param body message payload
	 * @throws Exception if that combination has no consumer list
	 */
	public void publish(String topic,String key, JsonObject body) throws Exception {

		if (getConsumres().get(topic+"-"+key) == null) {
			throw new Exception("Client consumer not found:" + topic+"-"+key);
		}
		
		JsonObject request = new JsonObject();
		request.put("body", body);
		request.put("targets", "*");
		
		
		getContext().eventBus().publish(topic+"-"+key, request);

	}

	private final Handler<EventBusMessage> clientHandler = new Handler<EventBusMessage>() {

		@Override
		public void handle(EventBusMessage event) {

			JsonObject messageBody = event.getBodyAsJsonObject();

			if (messageBody.getString("targets") == null || messageBody.getValue("targets").equals("*")) {
				for (Entry<Integer, WebSocketClient> target : clients.entrySet()) {
					target.getValue().getChannelHandlerContext()
							.writeAndFlush(new TextWebSocketFrame(messageBody.getJsonObject("body").toString()));
				}
			} else {
				List<Integer> targets = messageBody.getJsonArray("targets").asList();

				for (Integer targetId : targets) {
					ChannelHandlerContext target = clients.get(targetId).getChannelHandlerContext();
					target.writeAndFlush(new TextWebSocketFrame(messageBody.getJsonObject("body").toString()));
				}
			}

		}
	};

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/** {@return the consumres} */
	public Map<String, List<Integer>> getConsumres() {
		return consumres;
	}

	/** {@return the clients} */
	public Map<Integer, WebSocketClient> getClients() {
		return clients;
	}

}
