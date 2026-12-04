/**
 * Netty channel interfaces and transport adapters. Attach a receive handler to a
 * connected socket before exchanging messages. Writes return a Netty future, and
 * {@code writeAndFlush} requests an immediate flush of queued outbound data.
 * {@snippet :
 * import com.approok.core.socket.NetworkSocket;
 * import com.approok.core.message.AbstractInteractMessage;
 *
 * static void observe(NetworkSocket<AbstractInteractMessage> socket) {
 *     socket.handler(message -> System.out.println(message.getCode()));
 * }
 * }
 */
package com.approok.core.socket;
