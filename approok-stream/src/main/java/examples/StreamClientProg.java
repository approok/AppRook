package examples;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.security.Cipher;
import com.approok.stream.chain.BufferChain;
import com.approok.stream.chain.FileChain;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.type.SendDataMode;

/**
 * Sends a synthetic buffer to the local stream server on port 7502. Run from a directory
 * containing {@code resources/certs/example-tls.jks} and an PEM-encoded X.509 RSA public key at
 * {@code resources/certs/example-stream-public.pem}. The peer uses the matching PEM-encoded PKCS#8 private key.
 */
public class StreamClientProg {

	/** Creates a stream client prog with default field values. */
	public StreamClientProg() {
	}

	/**
	 * Runs the stream client prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		EventBusApplication streamServerApp = new EventBusApplication("StreamClient", AppRookConfig.defaultConfig());

		streamServerApp.<AppRookApplication>deploy(hndlrDeploy -> {
			System.out.println("Deployed");
			initStreamServer(hndlrDeploy.result());
		});

	}

	private static void initStreamServer(AppRookApplication result) {

		sendBuffer(result, "127.0.0.1", 7502);
	}

	private static void sendFile(AppRookApplication context, String path, String host, int port) {
		try {
			OutputProvider outputProvider = OutputProvider
					.create(null, true);

			FileChain fileChain = FileChain.create(context, Path.of(path), outputProvider, 1000 * 2096);
			fileChain.setData(new JsonObject());
			fileChain.setSendDataMode(SendDataMode.FIRST_PART);

			NetworkClientConfig networkConfig = new NetworkClientConfig();
			networkConfig.setKeyStoreConfig(StreamExampleFiles.keyStore());
			networkConfig.setSsl(true);

			SocketOutputTarget target = new SocketOutputTarget(context, fileChain.getId(), SocketAddress.inetSocketAddress(port, host), networkConfig,
					outputProvider.useCompress());

			outputProvider.addOutputTarget(target);

			fileChain.onChainLinkTransferException(f -> {
				System.out.println("fileChain -> exception");
				f.cause().printStackTrace();

			});

			fileChain.onChainTransferComplated(c -> {
				System.out.println("Transfer coplated.");
			});

			fileChain.send();

		} catch (Exception e) {
			e.printStackTrace();
		}
	}
	
	private static void sendBuffer(AppRookApplication context, String host, int port) {
		try {
			Cipher cipher = new Cipher(StreamExampleFiles.PUBLIC_KEY, null, "RSA");
			
			OutputProvider outputProvider = OutputProvider.create(cipher, true);

			ByteBuffer payload = ByteBuffer.wrap("AppRook sample payload".getBytes(StandardCharsets.UTF_8));
			BufferChain fileChain = BufferChain.create(context, outputProvider, payload, 1000 * 2096);
			fileChain.setSendDataMode(SendDataMode.FIRST_PART);
			fileChain.getData().put("source", "stream-example");
			
			NetworkClientConfig networkConfig = new NetworkClientConfig();
			networkConfig.setKeyStoreConfig(StreamExampleFiles.keyStore());
			networkConfig.setSsl(true);

			SocketOutputTarget target = new SocketOutputTarget(context, fileChain.getId(), SocketAddress.inetSocketAddress(port, host), networkConfig,
					outputProvider.useCompress());

			outputProvider.addOutputTarget(target);

			fileChain.onChainLinkTransferException(f -> {
				System.out.println("fileChain -> exception");
				f.cause().printStackTrace();

			});

			fileChain.onChainTransferComplated(c -> {
				System.out.println("Transfer coplated.");
			});

			fileChain.send();

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

}
