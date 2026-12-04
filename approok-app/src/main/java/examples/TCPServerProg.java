package examples;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.socket.tcp.TCPServerConfig;

/** Listens on loopback and acknowledges a message from {@link TCPClientProg}. */
public class TCPServerProg {

	static final String HOST = "127.0.0.1";
	static final String ACKNOWLEDGEMENT = "demo-ack";
	private static final int DEFAULT_PORT = 43101;

	/** Creates the TCP server example. */
	public TCPServerProg() {
	}

	/**
	 * Starts the example server. Press Ctrl+C to stop it.
	 *
	 * @param args optional port, defaulting to 43101
	 * @throws Exception if the server cannot start
	 */
	public static void main(String[] args) throws Exception {
		int port = port(args);
		var context = newContext("tcp-example-server");
		var server = new TCPServer(context, new TCPServerConfig().setHost(HOST).setPort(port));
		server.onClientConnected(socket -> socket.handler(message -> socket.writeAndFlush(ACKNOWLEDGEMENT)));
		var listening = new CompletableFuture<Void>();
		server.listen(result -> {
			if (result.succeeded()) {
				listening.complete(null);
			} else {
				listening.completeExceptionally(new IllegalStateException("Could not start the loopback example server."));
			}
		});
		try {
			listening.get(5, TimeUnit.SECONDS);
		} catch (Exception failure) {
			server.stop();
			stopContext(context);
			throw failure;
		}
		Runtime.getRuntime().addShutdownHook(new Thread(() -> {
			server.stop();
			stopContext(context);
		}, "tcp-example-shutdown"));
		System.out.printf("TCP example is listening on %s:%d.%n", HOST, port);
	}

	static int port(String[] args) {
		if (args.length == 0) {
			return DEFAULT_PORT;
		}
		try {
			int port = Integer.parseInt(args[0]);
			if (args.length == 1 && port > 0 && port <= 65535) {
				return port;
			}
		} catch (NumberFormatException ignored) {
		}
		throw new IllegalArgumentException("Supply one numeric TCP port between 1 and 65535.");
	}

	static Context newContext(String name) {
		var config = new AppRookConfig();
		config.setContextThreadCount(1);
		config.setWorkerThreadCount(1);
		var context = new Context(config) {};
		context.setId(name);
		return context;
	}

	static void stopContext(Context context) {
		context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
		context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
	}
}
