import { afterUpdate, cell, onChangeOf, ui, whenMounted } from './management-dom.js';
import {
  action, actionBar, actionLink, count, errorMessage, InventoryGrid, listenerState, listenerStatus, measurement, nodeLink,
  observation, partialNotice, properties, socketAddress, stateBadge, timestamp, useManagementInventory,
} from './management-view.js';
import { WorkloadDetailTimeline } from './detail-timeline-view.js';

const kinds = { application: 'Application', gateway: 'Gateway', cluster_discovery: 'Cluster discovery' };

function transport(server) {
  return server.tls ? 'HTTPS' : 'HTTP';
}

function endpoint(server) {
  const address = socketAddress(server.address);
  return server.address?.host ? transport(server).toLowerCase() + '://' + address + (server.rootPath ?? '') : address;
}

function errorText(failure) {
  switch (failure.data?.error) {
    case 'invalid_http_server_id':
      return 'A valid HTTP listener ID is required.';
    case 'http_server_not_found':
      return 'This HTTP listener was not found in the observed membership.';
    case 'http_server_observation_incomplete':
      return 'The node that owns this HTTP listener did not report. Try refreshing.';
    default:
      return failure.status === 401 ? '' : 'Could not load the HTTP listener observation. Try refreshing.';
  }
}

function listenerCard(server, labelNode, nodeName) {
  const kind = kinds[server.kind] ?? server.kind;
  return {
    id: server.id,
    title: endpoint(server),
    href: '#http-servers?id=' + encodeURIComponent(server.id),
    subtitle: kind + ' · ' + transport(server),
    status: listenerStatus(server.state),
    filters: { kind, transport: transport(server), node: { value: server.nodeId, label: nodeName } },
    metric: server.requestsPerSecond,
    fields: [
      ['Node', labelNode(server.nodeId, nodeName)],
      ['In flight', count(server.inFlightRequests)],
      ['Request rate', measurement(server.requestsPerSecond, '/s')],
      ['Request errors', count(server.errorCount)],
    ],
  };
}

function panel(id, title, content) {
  return ui('section', { class: 'data-panel http-section', 'aria-labelledby': id }, [ui('h3', { id }, title), content]);
}

function statusDistribution(statusCodes) {
  const codes = Object.entries(statusCodes).sort(([code], [other]) => Number(code) - Number(other));
  const total = codes.reduce((sum, [, value]) => sum + value, 0);
  if (total === 0) return ui('p', { class: 'data-empty' }, 'No terminal responses recorded.');

  return ui('ul', { class: 'http-status-codes', 'aria-label': 'Terminal responses by HTTP status code' }, codes.map(([code, value]) =>
    ui('li', { key: code }, [
      ui('span', { class: 'http-number' }, code),
      ui('span', { class: 'http-code-track', 'aria-hidden': 'true' }, ui('span', {
        class: ['http-code-fill', 'http-code-' + code[0]],
        style: { width: (value / total * 100) + '%' },
      })),
      ui('span', { class: 'http-number' }, count(value)),
    ]),
  ));
}

function listenerDetails(server, labelNode) {
  return ui('div', { class: 'http-info-grid' }, [
    panel('http-listener', 'Bind attempt', properties([
      ['Node', labelNode(server.nodeId, server.nodeName)],
      ['Root path', server.rootPath],
      ['Configured address', socketAddress(server.configuredAddress)],
      ['Bound address', socketAddress(server.boundAddress)],
      ['Started', timestamp(server.startedAt)],
      ['Ended', timestamp(server.endedAt)],
      ['Node observed', timestamp(server.observedAt)],
      ['Bind errors', count(server.bindErrors)],
      ['Listener ID', server.listenerId],
    ])),
    panel('http-requests', 'Requests', properties([
      ['Received', count(server.requests)],
      ['Completed', count(server.completedRequests)],
      ['In flight', count(server.inFlightRequests)],
      ['Aborted', count(server.abortedRequests)],
      ['Request rate', measurement(server.requestsPerSecond, '/s')],
      ['Rate window', measurement(server.rateWindowSeconds, ' s')],
      ['Requests in window', count(server.requestsInWindow)],
    ])),
    panel('http-status', 'Status codes', statusDistribution(server.statusCodes)),
    panel('http-responses', 'Response latency and errors', properties([
      ['Average response time', measurement(server.avgResponseMs, ' ms')],
      ['Maximum response time', measurement(server.maxResponseMs, ' ms')],
      ['4xx responses', count(server.clientErrorResponses)],
      ['5xx responses', count(server.serverErrorResponses)],
      ['Request errors (5xx + aborted)', count(server.errorCount)],
    ])),
  ]);
}

export const HttpServersView = {
  initialize(props, { emit }) {
    const { get, inventory, detail, loadInventory, refreshDetail } =
      useManagementInventory(emit, 'http-servers', () => props.serverId);
    const nodeNames = cell(new Map());
    const detailHeading = cell(null);

    function labelNode(nodeId, name) {
      return nodeLink({ nodeId, name: name || nodeNames.value.get(nodeId) });
    }

    whenMounted(() => get('nodes/list').then(
      data => { nodeNames.value = new Map(data.nodes.map(node => [node.nodeId, node.name])); },
      () => {}, // A node ID still links to the node when its name is unavailable.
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
          action('Refresh HTTP servers', 'Refreshing…', inventory.loading, loadInventory, true),
        ]),
        inventory.error && errorMessage(errorText(inventory.error)),
        inventory.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(snapshot, labelNode, 'HTTP listener data'),
        servers.length ? ui(InventoryGrid, {
          label: 'HTTP listener inventory', searchLabel: 'Search HTTP listeners', statusLabel: 'State', metricLabel: 'Request rate descending',
          filters: [['kind', 'Listener kind', 'All kinds'], ['transport', 'Transport', 'All transports'], ['node', 'Node', 'All nodes']],
          items: servers.map(server => listenerCard(server, labelNode, server.nodeName || nodeNames.value.get(server.nodeId) || server.nodeId)),
        })
          : ui('p', { class: 'data-empty', role: 'status' }, inventory.loading ? 'Loading HTTP servers…'
            : snapshot ? 'No HTTP listeners observed.' : 'HTTP listener inventory is unavailable.'),
      ];
    }

    function detailView() {
      const snapshot = detail.data;
      const server = snapshot?.server;
      return [
        actionBar(observation(snapshot?.observedAt, 'Last observed'), [
          actionLink('#http-servers', 'Back to HTTP servers'),
          action('Refresh details', 'Refreshing…', detail.loading, refreshDetail, true),
        ]),
        ui('div', { class: 'http-detail-heading' }, [
          ui('h2', { bind: detailHeading, tabindex: '-1' }, server ? endpoint(server) : 'HTTP listener details'),
          server && ui('div', { class: 'http-labels' }, [
            ui('span', kinds[server.kind] ?? server.kind),
            stateBadge(transport(server)),
            listenerState(server.state),
          ]),
        ]),
        detail.error && errorMessage(errorText(detail.error)),
        detail.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(detail.error?.data?.partial ? detail.error.data : snapshot, labelNode, 'HTTP listener data'),
        detail.loading && !snapshot && ui('p', { class: 'data-empty', role: 'status' }, 'Loading HTTP listener details…'),
        server && ui(WorkloadDetailTimeline, { key: server.id, kind: 'HTTP', resourceKey: server.id,
          listenerId: server.listenerId, historyKey: server.historyKey,
          sources: [{ nodeId: server.nodeId, name: server.nodeName }], onUnauthorized: () => emit('unauthorized') }),
        server && listenerDetails(server, labelNode),
      ];
    }

    return () => ui('div', { class: 'data-page' }, props.serverId == null ? inventoryView() : detailView());
  },
};
