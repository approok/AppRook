package com.approok.web.http.route;

import java.util.List;

/** Transport shape for a bounded, gateway-local read of the routing indexes. */
public final class GatewayMaintenanceObservation {
    public static final int MAX_ROUTES = 128;
    public static final int MAX_TARGETS = 16;
    public static final int MAX_METHODS = 16;
    public static final int MAX_PATH_LENGTH = 512;
    public static final int MAX_REPORT_BYTES = 768 * 1024;

    private GatewayMaintenanceObservation() {}

    public record Snapshot(String gatewayNodeId, String nodeId, long observedAt, String status, List<String> reasons,
                           boolean selectedIsGateway, String catalogInstance, Long catalogRevision, Long catalogObservedAt,
                           List<Route> routes) {}

    public record Route(String method, String path, String match, List<String> excludedMethods,
                        String selectedRole, String selectedState, List<String> remainingReadyNodeIds,
                        List<String> probeEligibleNodeIds, List<String> reasons) {}
}
