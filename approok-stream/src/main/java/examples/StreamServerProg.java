package examples;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;


import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.security.Cipher;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.provider.FileOutputTarget;
import com.approok.stream.provider.OutputProvider;
import com.approok.stream.provider.SocketOutputTarget;
import com.approok.stream.socket.StreamServer;

import io.netty.handler.ssl.SslProtocols;

/** Demonstrates receiving chains on a listening stream server and selecting a destination. */
public class StreamServerProg {

	/** Creates a stream server prog with default field values. */
	public StreamServerProg() {
	}

	/**
	 * Runs the stream server prog example with its configured inputs.
	 *
	 * @param args command-line arguments
	 */
	public static void main(String[] args) {

		EventBusApplication streamServerApp = new EventBusApplication("StreamServer", AppRookConfig.defaultConfig());

		streamServerApp.<AppRookApplication>deploy(hndlrDeploy -> {
			System.out.println("Deployed");
			try {
				initStreamClient(hndlrDeploy.result());
			} catch (IOException error) {
				error.printStackTrace();
			}
		});

	}

	private static void initStreamClient(AppRookApplication result) throws IOException {
		Path outputDirectory = StreamExampleFiles.outputDirectory(7502);

		TCPServerConfig tcpServerConfig = new TCPServerConfig();

		tcpServerConfig.setKeyStoreConfig(StreamExampleFiles.keyStore());
		tcpServerConfig.setSsl(true);
		tcpServerConfig.setSslHandshakeTimeout(1000);
		tcpServerConfig.setEnabledSecureTransportProtocols(Set.of(SslProtocols.TLS_v1_2));
		StreamServer server = new StreamServer(result, tcpServerConfig);

		server.setAddress(SocketAddress.inetSocketAddress(7502, "127.0.0.1"));

		server.addChainLinkReceivedListener((cl, op) -> {
			try {

				System.out.println(cl.getCompletionRate());
				op.write(cl).onFailure(f -> {
					System.out.println(f);
				}).onComplete(wh -> {
					if (cl.isChainComplated()) {
						wh.result().coplateChainTransfer().addListener(l -> {
							op.close(wh.result()).onComplete(hnldrClose -> {
								System.out.println("closed");
							});
						});

					}
				});

			} catch (Exception e) {
				e.printStackTrace();
			}
		});

		server.onNewChainTransferRequest(h -> {
			System.out.println("request in thread" + Thread.currentThread().getId());
			

			OutputProvider op = OutputProvider.create(new Cipher(null, StreamExampleFiles.PRIVATE_KEY, "RSA"), true);

			op.onChainLinkTransferComplated(hndlrTransfetComplete -> {
				hndlrTransfetComplete.nextChainLink();
				if (hndlrTransfetComplete.isChainComplated()) {
					System.out.println("request in thread" + Thread.currentThread().getId());
				}
			});

			h.getChain().setOutputProvider(op);

			h.getChain().onChainTransferComplated(new Handler<ChainLink>() {

				@Override
				public void handle(ChainLink event) {
					System.out.println("Chain transfer Completed");

				}
			});

			NetworkClientConfig networkConfig = new NetworkClientConfig();
			networkConfig.setKeyStoreConfig(StreamExampleFiles.keyStore());
			networkConfig.setSsl(true);

			SocketOutputTarget target = new SocketOutputTarget(result, h.getChain().getId(), SocketAddress.inetSocketAddress(7808, "127.0.0.1"), networkConfig, false);

			//op.addOutputTarget(target);

			SocketOutputTarget target2 = new SocketOutputTarget(result, h.getChain().getId(), SocketAddress.inetSocketAddress(7806, "127.0.0.1"), networkConfig, false);

			//op.addOutputTarget(target2);

			result.logger().info(null);

			op.onChainTransferComplated(new Handler<ChainLink>() {

				@Override
				public void handle(ChainLink event) {
					System.out.println("Output provider complated -> " + event.isChainComplated());

				}
			});

			/*
			 * 
			 * op.addOutputTarget(new SocketOutputTarget(result, h.getChain().getId(),
			 * SocketAddress.inetSocketAddress(7807, "127.0.0.1"), false));
			 */

			op.addOutputTarget(new FileOutputTarget(
					StreamExampleFiles.receivedFile(outputDirectory, h.getChain().getId()), h.getChain().getId(), false));

			op.initOutputs(h.getChain().getId()).onComplete(initComplete -> {
				h.onComplate().handle(Future.succeededFuture());
			}).onFailure(f -> {
				h.onComplate().handle(Future.failedFuture(f));
			});

		});

		server.onClientConnected(h -> {
			System.out.println(h);
		});

		server.onExceptionCaught(ex -> {
			ex.printStackTrace();
		});

		server.onChainTransferException(f -> {
			System.out.println(f.cause());
		});

		server.onClientClosed(h -> {
			h.close();
			h.closeFuture();
		});

		server.listen(h -> {
			System.out.println(h.succeeded());
		});

	}

}
