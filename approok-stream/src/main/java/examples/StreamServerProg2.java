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

/** Starts a receiving stream server with a configured output target for incoming chain data. */
public class StreamServerProg2 {

	/** Creates a stream server prog2 with default field values. */
	public StreamServerProg2() {
	}

	/**
	 * Runs the stream server prog2 example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {
		EventBusApplication streamServerApp = new EventBusApplication("StreamServer2", AppRookConfig.defaultConfig());

		streamServerApp.<AppRookApplication>deploy(hndlrDeploy -> {
			initStreamClient(hndlrDeploy.result());
		});

	}

	private static void initStreamClient(AppRookApplication result) {

		try {
			Path outputDirectory = StreamExampleFiles.outputDirectory(7806);
			TCPServerConfig tcpServerConfig = new TCPServerConfig();

			tcpServerConfig
					.setKeyStoreConfig(StreamExampleFiles.keyStore());
			tcpServerConfig.setSsl(true);
			StreamServer server = new StreamServer(result, tcpServerConfig);
			
			server.setAddress(SocketAddress.inetSocketAddress(7806, "127.0.0.1"));

			server.addChainLinkReceivedListener((cl,op) -> {
				try {
					System.out.println(cl.getCompletionRate());
					op.write(cl).onFailure(f -> {
						System.out.println(f);
					}).onComplete(wh -> {
						if (cl.isChainComplated()) {
							wh.result().coplateChainTransfer().addListener(l->{
								op.close(wh.result());
							});
						
						}
					});

				} catch (Exception e) {
					e.printStackTrace();
				}
			});

			server.onNewChainTransferRequest(h -> {
				try {
					System.out.println("request in thread" + Thread.currentThread().getId());
					OutputProvider op = OutputProvider
							.create(new Cipher(StreamExampleFiles.PUBLIC_KEY, StreamExampleFiles.PRIVATE_KEY, "RSA"), true);

					op.onChainLinkTransferComplated(hndlrTransfetComplete -> {
						hndlrTransfetComplete.nextChainLink();
					});
					h.getChain().setOutputProvider(op);

					h.getChain().onChainTransferComplated(c->{
						System.out.println("request in thread" + Thread.currentThread().getId());
					});
					
					op.addOutputTarget(new FileOutputTarget(
							StreamExampleFiles.receivedFile(outputDirectory, ((FileChain) h.getChain()).getFileName()),
							h.getChain().getId(), false));

					op.initOutputs(h.getChain().getId()).onComplete(initComplete -> {
						
					});
					
					
					
				} catch (Exception e) {
					e.printStackTrace();
				}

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
