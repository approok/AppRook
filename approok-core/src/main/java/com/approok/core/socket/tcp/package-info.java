/**
 * TCP clients and servers that run on Netty. Configure the address and TLS options
 * before connecting or listening. Register receive handlers after connection, and close
 * the client when the application is finished.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.socket.tcp.NetworkClientConfig;
 * import com.approok.core.socket.tcp.TCPClient;
 *
 * static TCPClient connect(Context context, String host, int port) {
 *     var client = new TCPClient(context, new NetworkClientConfig());
 *     client.connect(host, port).onSuccess(socket ->
 *             socket.handler(message -> System.out.println(message.getCode())))
 *             .onFailure(System.err::println);
 *     return client; // the caller closes it when finished
 * }
 * }
 */
package com.approok.core.socket.tcp;
