package examples;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;

/** Sends one synthetic message to the loopback server in {@link TCPServerProg}. */
public class TCPClientProg {

	/** Creates the TCP client example. */
	public TCPClientProg() {
	}

	/**
	 * Connects to the companion server and verifies its acknowledgement.
	 *
	 * @param args optional port, defaulting to 43101
	 * @throws Exception if connection, delivery, or acknowledgement fails
	 */
	public static void main(String[] args) throws Exception {
		int port = TCPServerProg.port(args);
		var context = TCPServerProg.newContext("tcp-example-client");
		var config = new NetworkClientConfig().setConnectTimeout(3000).setReconnectAttempts(0);
		var client = new TCPClient(context, config, TCPServerProg.HOST, port);
		try {
			var acknowledged = new CompletableFuture<Boolean>();
			client.connect().onComplete(connection -> {
				if (connection.failed()) {
					acknowledged.completeExceptionally(new IllegalStateException("Could not connect to the loopback example server."));
					return;
				}
				var socket = connection.result();
				socket.handler(message -> acknowledged.complete(
						TCPServerProg.ACKNOWLEDGEMENT.equals(message.getPayload().toString())));
				socket.onExceptionCaught(error -> acknowledged.completeExceptionally(
						new IllegalStateException("The TCP example exchange failed.")));
				socket.writeAndFlush("demo-ping").addListener(write -> {
					if (!write.isSuccess()) {
						acknowledged.completeExceptionally(new IllegalStateException("Could not send the demo message."));
					}
				});
			});
			if (!acknowledged.get(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException("Unexpected acknowledgement from the loopback example server.");
			}
			System.out.println("Received the demo acknowledgement.");
		} finally {
			client.close();
			TCPServerProg.stopContext(context);
		}
	}
}
