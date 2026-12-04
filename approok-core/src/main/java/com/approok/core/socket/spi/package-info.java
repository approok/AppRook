/**
 * Cluster transport for routing interaction messages. The communication service sends
 * an envelope to a known node and correlates replies. Register handlers for the service
 * operation codes before using the transport.
 * {@snippet :
 * import com.approok.core.socket.spi.CommunicationSpiConfig;
 *
 * var settings = new CommunicationSpiConfig().setMessageResponseTimeout(2_000);
 * }
 */
package com.approok.core.socket.spi;
