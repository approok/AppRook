package com.approok.web.http.route;

import java.util.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.function.Function;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.web.http.HttpEndpoint;
import com.approok.web.http.HttpEndpointHealth.Admission;
import com.approok.web.http.HttpProxyRoutingException;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Connection-bound catalogs, maintained by topology events and acknowledged route updates.
 * Only the affected node is reindexed. No periodic refresh or time-based catalog expiry.
 * Missing catalogs fail closed; deploy catalog-capable REST nodes before gateways.
 */
public final class GatewayRouteTable {
    private final Supplier<Map<String, ClusterNode>> members;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private final Map<String, State> states = new HashMap<>();
    private final Map<String, String> memberRoots = new HashMap<>();
    private final Map<String, Map<String, List<Route>>> exact = new HashMap<>(), prefixes = new HashMap<>();
    private final Map<String, Set<String>> roots = new HashMap<>();
    private final Map<HttpEndpoint, Integer> endpointCounts = new HashMap<>();
    // Survives catalog/session resets: an old HTTP exchange can outlive a cluster connection.
    private final Map<String, Integer> reservations = new HashMap<>();
    private final Map<String, java.util.concurrent.CompletableFuture<Void>> drains = new HashMap<>();

    /** Current route catalog from a member on a particular transport connection. */
    private record State(ClusterNode node, Object connection, HttpRouteCatalog catalog,
                         Map<HttpRouteDescriptor, String> operations, long observedAt) {}
    /** Route descriptor indexed together with the catalog that advertised it. */
    private record Route(State state, HttpRouteDescriptor descriptor) {}
    /**
     * Eligible upstream route selected from a particular advertised catalog revision.
     *
     * @param node cluster member owning the route
     * @param endpoint upstream HTTP destination
     * @param instance catalog publisher instance identifier
     * @param revision advertised catalog revision
     */
    public record Candidate(ClusterNode node, HttpEndpoint endpoint, String instance, long revision) {}

    /**
     * Creates a gateway route table with the supplied members.
     *
     * @param members supplier called when a value is needed
     */
    public GatewayRouteTable(Supplier<Map<String, ClusterNode>> members) { this.members = members; }

    /**
     * Atomically revalidate selection against withdrawal and reserve the complete proxy exchange.
     *
     * @param candidate candidate for this operation
     * @param method method for this operation
     * @param uri URI for this operation
     * @return the reserve result
     */
    public Runnable reserve(Candidate candidate, String method, String uri) {
        String path = HttpRouteMatcher.path(uri);
        lock.writeLock().lock();
        try {
            String id = candidate.node().id();
            State state = states.get(id);
            Map<String, List<Route>> matching = matchingRoutes(path);
            // Recheck only the selected node in the winning path bucket, not all its peers.
            if (state == null || state.node != candidate.node() || !available(state, members.get())
                    || !state.catalog.instance().equals(candidate.instance()) || state.catalog.revision() != candidate.revision()
                    || !state.catalog.endpoint().equals(candidate.endpoint()) || matching == null
                    || matching.getOrDefault(id, List.of()).stream().noneMatch(r -> r.descriptor.accepts(method)))
                throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
            reservations.merge(id, 1, Integer::sum);
            var released = new java.util.concurrent.atomic.AtomicBoolean();
            return () -> { if (released.compareAndSet(false, true)) release(id); };
        } finally { lock.writeLock().unlock(); }
    }

    private void release(String id) {
        java.util.concurrent.CompletableFuture<Void> drained = null;
        lock.writeLock().lock();
        try {
            if (reservations.computeIfPresent(id, (key, count) -> count == 1 ? null : count - 1) == null)
                drained = drains.remove(id);
        } finally { lock.writeLock().unlock(); }
        if (drained != null) drained.complete(null);
    }

    /**
     * Call after withdrawing the catalog. One shared waiter per node, regardless of update retries.
     *
     * @param id identifier
     * @return future representing the operation outcome
     */
    public java.util.concurrent.CompletableFuture<Void> whenDrained(String id) {
        lock.writeLock().lock();
        try {
            return reservations.containsKey(id) ? drains.computeIfAbsent(id, k -> new java.util.concurrent.CompletableFuture<>())
                    : java.util.concurrent.CompletableFuture.completedFuture(null);
        } finally { lock.writeLock().unlock(); }
    }

    /** A new subscription session must not serve catalogs cached before it stopped receiving updates. */
    public void clear() {
        lock.writeLock().lock();
        try { states.clear(); memberRoots.clear(); exact.clear(); prefixes.clear(); roots.clear(); endpointCounts.clear(); }
        finally { lock.writeLock().unlock(); }
    }

    /** Bootstrap only. Subsequent membership changes use memberChanged, without scanning the cluster. */
    public void reconcile() {
        lock.writeLock().lock();
        try {
            Map<String, ClusterNode> current = members.get();
            Set<String> ids = new HashSet<>(memberRoots.keySet()); ids.addAll(current.keySet());
            for (String id : ids) memberChanged(id, current.get(id));
        } finally { lock.writeLock().unlock(); }
    }
    /**
     * Refreshes routing state for a member from the current membership snapshot.
     *
     * @param id identifier of the changed member
     */
    public void memberChanged(String id) {
        lock.writeLock().lock();
        try { memberChanged(id, members.get().get(id)); }
        finally { lock.writeLock().unlock(); }
    }
    private void memberChanged(String id, ClusterNode node) {
        String root = root(node);
        if (root == null) { removeState(id); setRoot(id, null); return; }
        // Keep endpoint ownership across TCP reconnects. Availability still checks the exact connection.
        State state = states.get(id);
        setRoot(id, state == null ? root : state.catalog.rootPath());
    }
    private String root(ClusterNode node) {
        if (node == null || node.nodeType() == NodeType.GatewayApp
                || !Boolean.TRUE.equals(node.attribute("hasHttpEndPoint"))) return null;
        JsonObject endpoint = node.getParsedEndPointConfig();
        if (endpoint == null) return null;
        try { return HttpRouteMatcher.path(endpoint.getString("rootPath", "/")); }
        catch (IllegalArgumentException invalid) { return null; }
    }
    private void setRoot(String id, String root) {
        String previous = memberRoots.get(id);
        if (Objects.equals(previous, root)) return;
        if (previous != null) {
            Set<String> ids = roots.get(previous); ids.remove(id);
            if (ids.isEmpty()) roots.remove(previous);
            memberRoots.remove(id);
        }
        if (root != null) { memberRoots.put(id, root); roots.computeIfAbsent(root, k -> new HashSet<>()).add(id); }
    }
    /** {@return collection of endpoints} */
    public Set<HttpEndpoint> endpoints() {
        lock.readLock().lock();
        try { return Set.copyOf(endpointCounts.keySet()); }
        finally { lock.readLock().unlock(); }
    }
    /**
     * Tests whether the requested endpoint is present.
     *
     * @param endpoint endpoint for this operation
     * @return whether the requested endpoint is present
     */
    public boolean containsEndpoint(HttpEndpoint endpoint) {
        lock.readLock().lock();
        try { return endpointCounts.containsKey(endpoint); }
        finally { lock.readLock().unlock(); }
    }
    /**
     * Looks up the endpoint last advertised by the given member.
     *
     * @param id cluster member identifier
     * @return the advertised endpoint, or {@code null} if no catalog was recorded
     */
    public HttpEndpoint endpoint(String id) {
        lock.readLock().lock();
        try { State state = states.get(id); return state == null ? null : state.catalog.endpoint(); }
        finally { lock.readLock().unlock(); }
    }
    /**
     * Looks up the catalog associated with the supplied member and its current connection.
     *
     * @param node cluster member to look up
     * @return catalog if the member has a matching registration, or {@code null} otherwise
     */
    public HttpRouteCatalog catalog(ClusterNode node) {
        lock.readLock().lock();
        try {
            State state = states.get(node.id());
            return state != null && members.get().get(node.id()) == node && state.node == node
                    && state.connection == node.getComSocket() ? state.catalog : null;
        } finally { lock.readLock().unlock(); }
    }
    /**
     * Updates the current value.
     *
     * @param node cluster node targeted by this operation
     * @param connection connection for this operation
     * @param catalog catalog for this operation
     * @return whether the operation succeeded
     */
    public boolean update(ClusterNode node, Object connection, HttpRouteCatalog catalog) {
        return updateAdvertisement(node, connection, new HttpRouteAdvertisement(catalog, Map.of()));
    }

    /**
     * Applies routing and OpenAPI operations together under the catalog revision.
     *
     * @param node the node whose advertisement was received
     * @param connection the cluster connection that supplied the advertisement
     * @param advertisement the routes and metadata announced by the node
     * @return whether the advertisement was accepted
     */
    public boolean updateAdvertisement(ClusterNode node, Object connection, HttpRouteAdvertisement advertisement) {
        HttpRouteCatalog catalog = advertisement.catalog();
        lock.writeLock().lock();
        try {
            if (members.get().get(node.id()) != node || node.getComSocket() != connection
                    || connection == null || !node.id().equals(catalog.nodeId()) || root(node) == null) return false;
            State old = states.get(node.id());
            if (old != null && old.node == node && old.connection == connection) {
                if (!old.catalog.instance().equals(catalog.instance()) || old.catalog.revision() > catalog.revision()) return false;
                if (old.catalog.revision() == catalog.revision()) return old.catalog.equals(catalog);
            }
            removeState(node.id());
            State state = new State(node, connection, catalog, advertisement.operations(), System.currentTimeMillis());
            states.put(node.id(), state);
            endpointCounts.merge(catalog.endpoint(), 1, Integer::sum);
            setRoot(node.id(), catalog.rootPath());
            for (HttpRouteDescriptor descriptor : catalog.routes()) {
                Route route = new Route(state, descriptor);
                add(exact, descriptor.path(), node.id(), route);
                if (descriptor.prefix()) add(prefixes, descriptor.path(), node.id(), route);
            }
            return true;
        } finally { lock.writeLock().unlock(); }
    }

    /**
     * Returns whether a known Gateway route owns the path and method, including during withdrawal.
     *
     * @param method the HTTP request method
     * @param uri the HTTP request URI
     * @return whether a route matches this method and URI
     */
    public boolean hasRoute(String method, String uri) {
        String path = HttpRouteMatcher.path(uri);
        lock.readLock().lock();
        try {
            var routes = matchingRoutes(path);
            return routes != null && routes.values().stream().flatMap(List::stream)
                    .anyMatch(route -> route.descriptor.accepts(method));
        } finally { lock.readLock().unlock(); }
    }

    /**
     * Returns the documented operations whose current route candidates agree on the contract.
     *
     * @param gatewayRoot the public base URL used to describe this gateway
     * @return the OpenAPI document built from the current advertisements
     */
    public JsonObject openApiDocument(String gatewayRoot) {
        Map<HttpRouteDescriptor, String> agreed = new HashMap<>();
        lock.readLock().lock();
        try {
            Map<String, ClusterNode> current = members.get();
            for (var entry : exact.entrySet()) {
                var candidates = entry.getValue().values().stream()
                        .filter(routes -> available(routes.getFirst().state, current)).toList();
                var documented = new HashSet<HttpRouteDescriptor>();
                for (var routes : candidates) {
                    for (Route route : routes) {
                        if (route.state.operations.containsKey(route.descriptor)) documented.add(route.descriptor);
                    }
                }
                for (HttpRouteDescriptor descriptor : documented) {
                    var matching = candidates.stream()
                            .filter(routes -> routes.stream().anyMatch(route -> route.descriptor.accepts(descriptor.method())))
                            .map(routes -> routes.getFirst().state.operations.get(descriptor)).toList();
                    String first = matching.getFirst();
                    if (first == null) continue;
                    var operation = new JsonObject(first).toMap();
                    if (matching.stream().allMatch(json -> json != null && (first.equals(json)
                            || operation.equals(new JsonObject(json).toMap())))) {
                        agreed.put(descriptor, first);
                    }
                }
            }
        } finally { lock.readLock().unlock(); }
        return HttpOpenApi.gatewayDocument(gatewayRoot, agreed);
    }
    private void add(Map<String, Map<String, List<Route>>> index, String path, String id, Route route) {
        index.computeIfAbsent(path, k -> new HashMap<>()).computeIfAbsent(id, k -> new ArrayList<>()).add(route);
    }
    private void removeState(String id) {
        State old = states.remove(id);
        if (old == null) return;
        endpointCounts.computeIfPresent(old.catalog.endpoint(), (key, count) -> count == 1 ? null : count - 1);
        for (HttpRouteDescriptor route : old.catalog.routes()) {
            remove(exact, route.path(), id);
            if (route.prefix()) remove(prefixes, route.path(), id);
        }
    }
    private void remove(Map<String, Map<String, List<Route>>> index, String path, String id) {
        Map<String, List<Route>> entries = index.get(path);
        if (entries != null) { entries.remove(id); if (entries.isEmpty()) index.remove(path); }
    }
    /**
     * Returns collection of candidates.
     *
     * @param method method for this operation
     * @param uri URI for this operation
     * @param excluded excluded for this operation
     * @return collection of candidates
     */
    public List<Candidate> candidates(String method, String uri, Set<HttpEndpoint> excluded) {
        String path;
        try { path = HttpRouteMatcher.path(uri); }
        catch (IllegalArgumentException badPath) { throw new HttpProxyRoutingException(HttpResponseStatus.BAD_REQUEST); }
        lock.readLock().lock();
        try {
            Map<String, ClusterNode> current = members.get();
            Map<String, List<Route>> routes = matchingRoutes(path);
            String parent = path;
            if (routes == null) {
                parent = path;
                while (true) {
                    for (String id : roots.getOrDefault(parent, Set.of())) {
                        State state = states.get(id);
                        if (state == null || !available(state, current))
                            throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
                    }
                    if (parent.equals("/")) break;
                    parent = parent(parent);
                }
                throw new HttpProxyRoutingException(HttpResponseStatus.NOT_FOUND);
            }
            Map<String, Candidate> candidates = new LinkedHashMap<>();
            Set<String> allowed = new TreeSet<>();
            boolean supported = false, anyAvailable = false;
            for (List<Route> entries : routes.values()) for (Route route : entries) {
                State state = route.state;
                boolean available = available(state, current); anyAvailable |= available;
                if (!route.descriptor.accepts(method)) { allowed.add(route.descriptor.method()); continue; }
                supported = true;
                HttpRouteCatalog catalog = state.catalog;
                if (!available || excluded != null && excluded.contains(catalog.endpoint())) continue;
                candidates.put(state.node.id(), new Candidate(state.node, catalog.endpoint(), catalog.instance(), catalog.revision()));
            }
            if (!supported && anyAvailable) throw new HttpProxyRoutingException(HttpResponseStatus.METHOD_NOT_ALLOWED, allowed);
            if (candidates.isEmpty()) throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
            return List.copyOf(candidates.values());
        } finally { lock.readLock().unlock(); }
    }
    private Map<String, List<Route>> matchingRoutes(String path) {
        Map<String, List<Route>> routes = exact.get(path);
        while (routes == null) {
            routes = prefixes.get(path);
            if (routes != null || path.equals("/")) break;
            path = parent(path);
        }
        return routes;
    }

    /** Observes the exact and prefix buckets used for routing without reserving routes or upstream exchanges. */
    public GatewayMaintenanceObservation.Snapshot maintenanceObservation(String gatewayId, String selectedId,
            boolean selectedIsGateway, boolean endpointExpected, boolean acceptingTraffic, Function<HttpEndpoint, Admission> admission) {
        long observedAt;
        State selected;
        MaintenanceView view;
        lock.readLock().lock();
        try {
            observedAt = System.currentTimeMillis();
            Map<String, ClusterNode> current = members.get();
            view = new MaintenanceView(gatewayId, selectedId, selectedIsGateway, acceptingTraffic, admission);
            selected = states.get(selectedId);
            if (!acceptingTraffic) view.reasons.add("gateway_not_listening");
            if (!selectedIsGateway && endpointExpected && selected == null) view.reasons.add("selected_catalog_missing");
            if (!selectedIsGateway && selected != null && !connectionCurrent(selected, current)) view.reasons.add("selected_catalog_stale");
            view.inspectCatalogCoverage(current);
            if (selectedIsGateway) {
                view.all(exact, "exact", current);
                view.all(prefixes, "prefix", current);
            } else if (selected != null) {
                int visited = 0;
                for (var descriptor : selected.catalog.routes()) {
                    if (++visited > MaintenanceView.MAX_BUCKET_BINDINGS) {
                        view.reasons.add("route_binding_limit");
                        break;
                    }
                    if (view.full()) break;
                    view.capture(descriptor.path(), "exact", exact.get(descriptor.path()), current);
                    if (descriptor.prefix() && !view.full()) {
                        view.capture(descriptor.path(), "prefix", prefixes.get(descriptor.path()), current);
                    }
                }
            }
        } finally { lock.readLock().unlock(); }
        view.complete();
        String status = !view.reasons.isEmpty() ? "partial" : selected == null && !selectedIsGateway ? "not_applicable" : "observed";
        return new GatewayMaintenanceObservation.Snapshot(gatewayId, selectedId, observedAt, status, List.copyOf(view.reasons),
                selectedIsGateway, selected == null ? null : selected.catalog.instance(), selected == null ? null : selected.catalog.revision(),
                selected == null ? null : selected.observedAt, List.copyOf(view.routes));
    }

    private final class MaintenanceView {
        private static final int MAX_INDEX_STATES = 128;
        private static final int MAX_BUCKET_BINDINGS = 512;
        private static final int MAX_REPORT_BINDINGS = 8192;
        private final String selectedId;
        private final boolean gatewaySelected;
        private final boolean acceptingTraffic;
        private final Function<HttpEndpoint, Admission> admission;
        private final String role;
        private final Map<State, Boolean> live = new IdentityHashMap<>();
        private final Map<State, String> readiness = new IdentityHashMap<>();
        private final Set<ObservedBucket> seen = new HashSet<>();
        private final List<BucketSnapshot> buckets = new ArrayList<>();
        private final List<GatewayMaintenanceObservation.Route> routes = new ArrayList<>();
        private final Set<String> reasons = new LinkedHashSet<>();
        private int capturedBindings;

        MaintenanceView(String gatewayId, String selectedId,
                boolean gatewaySelected, boolean acceptingTraffic, Function<HttpEndpoint, Admission> admission) {
            this.selectedId = selectedId;
            this.gatewaySelected = gatewaySelected;
            this.acceptingTraffic = acceptingTraffic;
            this.admission = admission;
            role = !gatewaySelected ? "upstream" : selectedId.equals(gatewayId) ? "ingress" : "other_gateway";
        }

        void inspectCatalogCoverage(Map<String, ClusterNode> current) {
            int visited = 0;
            for (String nodeId : memberRoots.keySet()) {
                if (++visited > MAX_INDEX_STATES) { reasons.add("catalog_limit"); return; }
                State state = states.get(nodeId);
                if (state == null || !connectionCurrent(state, current)) reasons.add("catalogs_incomplete");
            }
        }

        void all(Map<String, Map<String, List<Route>>> index, String match, Map<String, ClusterNode> current) {
            for (var entry : index.entrySet()) {
                if (full()) break;
                capture(entry.getKey(), match, entry.getValue(), current);
            }
        }

        boolean full() {
            if (capturedBindings < MAX_REPORT_BINDINGS && seen.size() < GatewayMaintenanceObservation.MAX_ROUTES) return false;
            reasons.add("route_limit");
            return true;
        }

        void capture(String path, String match, Map<String, List<Route>> indexed, Map<String, ClusterNode> current) {
            if (indexed == null || "exact".equals(match) && "/".equals(path) || !seen.add(new ObservedBucket(path, match))) return;
            if (path.length() > GatewayMaintenanceObservation.MAX_PATH_LENGTH || path.chars().anyMatch(c -> c < 32 || c == 127)) {
                reasons.add("route_limit");
                return;
            }
            var entries = new ArrayList<Route>();
            var selected = indexed.getOrDefault(selectedId, List.of());
            if (!gatewaySelected && selected.isEmpty()) return;
            int limit = Math.min(MAX_BUCKET_BINDINGS, MAX_REPORT_BINDINGS - capturedBindings);
            for (var route : selected) {
                if (entries.size() == limit) break;
                entries.add(route);
            }
            int selectedCount = entries.size();
            boolean limited = entries.size() < selected.size();
            for (var entry : indexed.entrySet()) {
                if (limited) break;
                if (selectedId.equals(entry.getKey())) continue;
                for (var route : entry.getValue()) {
                    if (entries.size() == limit) { limited = true; break; }
                    entries.add(route);
                }
            }
            capturedBindings += entries.size();
            for (var entry : entries) live.computeIfAbsent(entry.state, state -> connectionCurrent(state, current));
            buckets.add(new BucketSnapshot(path, match, entries, List.copyOf(entries.subList(0, selectedCount)), limited));
        }

        void complete() {
            for (var bucket : buckets) {
                if (routes.size() == GatewayMaintenanceObservation.MAX_ROUTES) { reasons.add("route_limit"); break; }
                add(bucket);
            }
            if (routes.stream().anyMatch(route -> !route.reasons().isEmpty())) reasons.add("route_evidence_incomplete");
            routes.sort(Comparator.comparing(GatewayMaintenanceObservation.Route::path)
                    .thenComparing(GatewayMaintenanceObservation.Route::match)
                    .thenComparing(GatewayMaintenanceObservation.Route::method, Comparator.nullsLast(Comparator.naturalOrder())));
        }

        private void add(BucketSnapshot bucket) {
            var entries = bucket.routes;
            entries.sort(Comparator.comparing(entry -> entry.state.node.id()));
            boolean limited = bucket.limited;
            var methods = new TreeSet<String>();
            boolean wildcard = false;
            for (var entry : entries) {
                String method = entry.descriptor.method();
                if (method == null) wildcard = true;
                else if (method.length() <= 32) methods.add(method);
                else limited = true;
            }
            if (methods.size() > GatewayMaintenanceObservation.MAX_METHODS) limited = true;
            var explicit = methods.stream().limit(GatewayMaintenanceObservation.MAX_METHODS).toList();
            for (String method : explicit) addMethod(bucket.path, bucket.match, method, List.of(), entries, bucket.selected, limited);
            if (wildcard && !limited) addMethod(bucket.path, bucket.match, null, explicit, entries, bucket.selected, false);
            if (limited) reasons.add("route_binding_limit");
        }

        private void addMethod(String path, String match, String method, List<String> excluded, List<Route> entries,
                List<Route> selected, boolean limited) {
            if (routes.size() == GatewayMaintenanceObservation.MAX_ROUTES) { reasons.add("route_limit"); return; }
            if (!gatewaySelected && selected.stream().noneMatch(route -> route.descriptor.accepts(method))) return;
            var ready = new TreeSet<String>();
            var probes = new TreeSet<String>();
            var destinations = new HashSet<HttpEndpoint>();
            if (!selected.isEmpty()) destinations.add(selected.getFirst().state.catalog.endpoint());
            String selectedState = gatewaySelected ? acceptingTraffic ? "listening" : "not_listening"
                    : readiness.computeIfAbsent(selected.getFirst().state, this::state);
            var qualifying = new HashSet<String>();
            for (Route route : entries) {
                var state = route.state;
                if (!route.descriptor.accepts(method) || state.node.id().equals(selectedId) || !qualifying.add(state.node.id())) continue;
                String status = readiness.computeIfAbsent(state, this::state);
                if (!"ready".equals(status) && !"probe_eligible".equals(status)) continue;
                if (!destinations.add(state.catalog.endpoint())) continue;
                if (ready.size() + probes.size() == GatewayMaintenanceObservation.MAX_TARGETS) { limited = true; break; }
                ("ready".equals(status) ? ready : probes).add(state.node.id());
            }
            routes.add(new GatewayMaintenanceObservation.Route(method, path, match, excluded, role, selectedState,
                    List.copyOf(ready), List.copyOf(probes), limited ? List.of("route_binding_limit") : List.of()));
        }

        private String state(State state) {
            if (!live.get(state)) return "stale";
            if (!state.catalog.ready()) return "withdrawn";
            if (!acceptingTraffic) return "unknown";
            return switch (admission.apply(state.catalog.endpoint())) {
                case READY -> "ready";
                case PROBE_ELIGIBLE -> "probe_eligible";
                case BLOCKED -> "circuit_blocked";
            };
        }
    }

    private record BucketSnapshot(String path, String match, List<Route> routes, List<Route> selected, boolean limited) {}
    private record ObservedBucket(String path, String match) {}
    private static String parent(String path) {
        int slash = path.lastIndexOf('/'); return slash <= 0 ? "/" : path.substring(0, slash);
    }
    private boolean available(State state, Map<String, ClusterNode> current) {
        return state.catalog.ready() && connectionCurrent(state, current);
    }

    private boolean connectionCurrent(State state, Map<String, ClusterNode> current) {
        var connection = state.node.getComSocket();
        return current.get(state.node.id()) == state.node && state.connection == connection
                && connection != null && connection.isActive();
    }
}
