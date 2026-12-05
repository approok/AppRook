package examples;

import java.nio.file.Path;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.security.Cipher;
import com.approok.stream.chain.FileChain;
import com.approok.stream.provider.FileOutputTarget;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.socket.StreamServer;

/** Starts a stream server and adds a destination when an incoming transfer is accepted. */
public class StreamServerProg3 {

	/** Creates a stream server prog3 with default field values. */
	public StreamServerProg3() {
	}

	/**
	 * Runs the stream server prog3 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		EventBusApplication streamServerApp = new EventBusApplication("StreamServer3", AppRookConfig.defaultConfig());

		streamServerApp.<AppRookApplication>deploy(hndlrDeploy -> {
			initStreamClient(hndlrDeploy.result());
		});

	}

	private static void initStreamClient(AppRookApplication result) {

		try {
			Path outputDirectory = StreamExampleFiles.outputDirectory(7807);
			StreamServer server = new StreamServer(result, new TCPServerConfig());
			server.setAddress(SocketAddress.inetSocketAddress(7807, "127.0.0.1"));

			OutputProvider op = OutputProvider
					.create(new Cipher(StreamExampleFiles.PUBLIC_KEY, StreamExampleFiles.PRIVATE_KEY, "RSA"), true);

			/*
			 * server.addChainLinkReceivedListener(h -> { try { op.write(h).onFailure(f -> {
			 * System.out.println(f); }).onComplete(wh -> { if (h.isChainComplated()) {
			 * wh.result().coplateChainTransfer(); op.close(wh.result()); } else {
			 * wh.result().nextChainLink(); } });
			 * 
			 * } catch (Exception e) { e.printStackTrace(); } });
			 */
			server.onNewChainTransferRequest(h -> {

				op.addOutputTarget(new FileOutputTarget(StreamExampleFiles.receivedFile(outputDirectory, ((FileChain) h.getChain()).getFileName()), h.getChain().getId(), false));
				op.initOutputs(h.getChain().getId()).onComplete(initComplete -> {
				
				});

			});

			server.onClientConnected(h -> {
				System.out.println("Client connected -> " + h.remoteAddress());
			});

			server.onExceptionCaught(ex -> {
				ex.printStackTrace();
			});

			server.listen(h -> {
				System.out.println(h.succeeded());
			});

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

}
