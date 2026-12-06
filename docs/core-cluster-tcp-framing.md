# Core cluster TCP framing

Core cluster communication and TCP discovery use the legacy TCP message format.
An inbound limit counts the serialized message bytes before the delimiter. It
does not count the delimiter or TLS overhead.

## Configure the inbound limit

Set the limits before cluster startup. The communication and TCP discovery
listeners have separate settings. Clients apply the matching limit when
receiving data on each kind of connection.

```java
clusterConfig.getCommunicationSpiConfig().setMaxInboundFrameBytes(8 * 1024 * 1024);
clusterConfig.getDiscoverySpiConfig().setMaxInboundFrameBytes(256 * 1024);
```

The numbers are example values. Size each limit for the largest supported
serialized message and include the message envelope, cache values, and any
encoding overhead in that budget. An endpoint closes an over-limit connection
before decoding that message. The limits apply to Core cluster TCP. HTTP
discovery uses its own HTTP settings and Stream has its own frame limit.

A zero value retains legacy transport behavior and is the default for existing
configurations. Upgrade members with the existing wire format, then set positive
limits and reconnect peers. Verify request, reply, cache traffic, and discovery
during the rollout. To reverse a problematic limit, restore the previous setting
and restart the listener or reconnect the client.

## Plan for length-prefixed frames

Keep the legacy endpoint available while 0.1.0 members are supported. Introduce
a versioned endpoint for the new framing and advertise it only to peers with
explicit support. Establish the framing version before the first frame and keep
it for the connection lifetime. The receiver checks the declared length before
allocating a message buffer. Use the same TLS and peer admission policy on both
endpoints.

Verify legacy client and legacy server interoperability in both mixed-version
directions. On the new endpoint, verify ordinary requests and replies, delimiter
text in message bodies, exact-limit frames, rejection above the limit, and
cleanup after an incomplete frame or a closed connection. Test reconnects and
rollback without switching formats within a live connection. Roll back by
withdrawing the new endpoint and reconnecting through the legacy listener.
Retire the legacy endpoint and choose a finite default after agreeing on the
supported peer versions and measuring the maximum frame sizes of supported workloads.
