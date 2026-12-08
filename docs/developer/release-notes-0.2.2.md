# AppRook 0.2.2 release notes (in development)

## Gateway load balancing

Gateways can compare the active request counts of two eligible upstreams and select the less busy destination. A separate setting allows a request that has not been written upstream to use spare capacity when its selected endpoint's queue is full. Both behaviors are opt-in. Endpoint pool snapshots and logs now include assigned requests, time spent in the connection queue and total assignment duration. [Configuration and measurements](configs/network.md#gateway)
