import { afterUpdate, cell, onChangeOf, ui, whenMounted } from './management-dom.js';
import {
  action, actionBar, actionLink, count, errorMessage, InventoryGrid, listenerState, listenerStatus, measurement, nodeLink,
  observation, partialNotice, properties, socketAddress, stateBadge, timestamp, useManagementInventory,
} from './management-view.js';
import { WorkloadDetailTimeline } from './detail-timeline-view.js';

const kindLabels = {
  application: 'Application',
  cluster_communication: 'Cluster communication',
  cluster_discovery: 'Cluster discovery',
};
function bytes(value) {
  return Number.isFinite(value) ? count(value) + ' B' : '—';
}

function describeError(failure, fallback) {
  switch (failure.data?.error) {
    case 'invalid_tcp_server_id':
      return 'A valid TCP listener ID is required.';
    case 'tcp_server_not_found':
      return 'This TCP listener was not found in the observed membership.';
    case 'tcp_server_observation_incomplete':
      return 'The node that owns this TCP listener did not report. Try refreshing.';
    default:
      return failure.status === 401 ? '' : fallback;
  }
}

function listenerCard(server, labelNode, nodeName) {
  const kind = kindLabels[server.kind] ?? server.kind;
  const transport = server.tls ? 'TLS' : 'TCP';
  return {
    id: server.id,
    title: socketAddress(server.address),
    href: '#tcp-servers?id=' + encodeURIComponent(server.id),
    subtitle: kind + ' · ' + transport,
    status: listenerStatus(server.state),
    filters: { kind, transport, node: { value: server.nodeId, label: nodeName } },
    metric: server.activeConnections,
    fields: [
      ['Node', labelNode(server.nodeId, nodeName)],
      ['Active connections', count(server.activeConnections)],
      ['Open rate', measurement(server.opensPerSecond, '/s')],
      ['Errors', count(server.errorCount)],
    ],
  };
}

function infoPanel(id, title, fields) {
  return ui('section', { class: 'data-panel tcp-section', 'aria-labelledby': id }, [
    ui('h3', { id }, title),
    properties(fields),
  ]);
}

function listenerDetails(server, labelNode) {
  return ui('div', { class: 'tcp-info-grid' }, [
    infoPanel('tcp-listener', 'Bind attempt', [
      ['Node', labelNode(server.nodeId, server.nodeName)],
      ['Listener ID', server.listenerId],
      ['Configured address', socketAddress(server.configuredAddress)],
      ['Bound address', socketAddress(server.boundAddress)],
      ['Started', timestamp(server.startedAt)],
      ['Ended', timestamp(server.endedAt)],
      ['Node observed', timestamp(server.observedAt)],
    ]),
    infoPanel('tcp-connections', 'Connections', [
      ['Active accepted sockets', count(server.activeConnections)],
      ['Opened since bind', count(server.openedConnections)],
      ['Closed since bind', count(server.closedConnections)],
      ['Rate window', Number.isFinite(server.rateWindowSeconds) ? count(server.rateWindowSeconds) + ' s' : '—'],
      ['Open rate', measurement(server.opensPerSecond, '/s')],
      ['Close rate', measurement(server.closesPerSecond, '/s')],
      ['Opened in window', count(server.opensInWindow)],
      ['Closed in window', count(server.closesInWindow)],
    ]),
    infoPanel('tcp-bytes', 'Transport bytes', [
      ['Read', bytes(server.bytesRead)],
      ['Written successfully', bytes(server.bytesWritten)],
    ]),
    infoPanel('tcp-errors', 'Errors', [
      ['Total', count(server.errorCount)],
      ['Bind', count(server.errors?.bind)],
      ['TLS handshake', count(server.errors?.tlsHandshake)],
      ['Channel', count(server.errors?.channel)],
      ['Message', count(server.errors?.message)],
      ['Write', count(server.errors?.write)],
    ]),
  ]);
}

export const TcpServersView = {
  initialize(props, { emit }) {
    const { get, inventory, detail, loadInventory, refreshDetail } =
      useManagementInventory(emit, 'tcp-servers', () => props.serverId);
    const nodeNames = cell(new Map());
    const detailHeading = cell(null);

    function labelNode(nodeId, name) {
      return nodeLink({ nodeId, name: name || nodeNames.value.get(nodeId) });
    }

    whenMounted(() => get('nodes/list').then(
      data => { nodeNames.value = new Map(data.nodes.map(node => [node.nodeId, node.name])); },
      () => {}, // The listener's node ID remains available without a name lookup.
    ));

    onChangeOf(() => props.serverId, id => {
      if (id != null) afterUpdate(() => {
        if (props.serverId === id) detailHeading.value?.focus({ preventScroll: true });
      });
    }, { immediate: true });

    function inventoryView() {
      const snapshot = inventory.data;
      const servers = snapshot?.servers ?? [];
      return [
        actionBar(snapshot && [
          ui('p', { class: 'inventory-count' }, count(servers.length) + (servers.length === 1 ? ' listener' : ' listeners')),
          observation(snapshot.observedAt, 'Last observed'),
        ], [
          action('Refresh TCP servers', 'Refreshing…', inventory.loading, loadInventory, true),
        ]),
        inventory.error && errorMessage(describeError(inventory.error, 'Could not load TCP servers. Try refreshing.')),
        inventory.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(snapshot, labelNode, 'TCP listener data'),
        servers.length ? ui(InventoryGrid, {
          label: 'TCP listener inventory', searchLabel: 'Search TCP listeners', statusLabel: 'State', metricLabel: 'Active connections descending',
          filters: [['kind', 'Listener kind', 'All kinds'], ['transport', 'Transport', 'All transports'], ['node', 'Node', 'All nodes']],
          items: servers.map(server => listenerCard(server, labelNode, server.nodeName || nodeNames.value.get(server.nodeId) || server.nodeId)),
        })
          : ui('p', { class: 'data-empty', role: 'status' }, inventory.loading ? 'Loading TCP servers…'
            : snapshot ? 'No TCP listeners observed.' : 'TCP listener inventory is unavailable.'),
      ];
    }

    function detailView() {
      const snapshot = detail.data;
      const server = snapshot?.server;
      return [
        actionBar(observation(snapshot?.observedAt, 'Last observed'), [
          actionLink('#tcp-servers', 'Back to TCP servers'),
          action('Refresh details', 'Refreshing…', detail.loading, refreshDetail, true),
        ]),
        ui('div', { class: 'tcp-detail-heading' }, [
          ui('h2', { bind: detailHeading, tabindex: '-1' }, server ? socketAddress(server.address) : 'TCP listener details'),
          server && ui('div', { class: 'tcp-labels' }, [
            ui('span', kindLabels[server.kind] ?? server.kind),
            stateBadge(server.tls ? 'TLS' : 'TCP'),
            listenerState(server.state),
          ]),
        ]),
        detail.error && errorMessage(describeError(detail.error, 'Could not load TCP listener details. Try refreshing.')),
        detail.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(detail.error?.data?.partial ? detail.error.data : snapshot, labelNode, 'TCP listener data'),
        detail.loading && !snapshot && ui('p', { class: 'data-empty', role: 'status' }, 'Loading TCP listener details…'),
        server && ui(WorkloadDetailTimeline, { key: server.id, kind: 'TCP', resourceKey: server.id, historyKey: server.historyKey,
          sources: [{ nodeId: server.nodeId, name: server.nodeName }], onUnauthorized: () => emit('unauthorized') }),
        server && listenerDetails(server, labelNode),
      ];
    }

    return () => ui('div', { class: 'data-page' }, props.serverId == null ? inventoryView() : detailView());
  },
};
