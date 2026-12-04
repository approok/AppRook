import { afterUpdate, cell, onChangeOf, ui, whenMounted } from './management-dom.js';
import {
  action, actionBar, actionLink, count, errorMessage, InventoryGrid, nodeLink, observation, partialNotice, percentageOf,
  properties, stateBadge, tablePanel, timestamp, useManagementInventory,
} from './management-view.js';
import { InfrastructureHistoryView } from './infrastructure-history-view.js';

const modes = { LOCAL: 'Local', REPLICATED: 'Replicated', PARTITIONED: 'Partitioned' };
const primaryStates = {
  ready: ['Ready', 'good'],
  not_ready: ['Not ready', 'warning'],
  unavailable: ['Unavailable', 'danger'],
  unknown: ['Unknown', 'neutral'],
  conflict: ['Conflict', 'danger'],
};
const replicationStates = {
  not_applicable: ['Not applicable', 'neutral'],
  degraded: ['Degraded', 'warning'],
  blocked: ['Blocked', 'danger'],
  pending: ['Pending', 'warning'],
  idle: ['Outbox empty', 'good'],
};
const observationStates = {
  ok: ['Reported', 'good'],
  timeout: ['Timed out', 'warning'],
  unavailable: ['Unavailable', 'danger'],
  not_present: ['Cache absent', 'neutral'],
  not_member: ['Outside membership', 'neutral'],
};

function badge(states, state) {
  return stateBadge(...stateInfo(states, state));
}

const stateInfo = (states, state) => states[state] ?? ['Unknown', 'neutral'];
const cacheMode = cache => modes[cache.mode] ?? cache.mode;
const cacheScope = cache => cache.scope === 'node' ? 'Node scope' : 'Cluster scope';

function cacheType(cache) {
  return cacheMode(cache) + ' · ' + cacheScope(cache);
}

function measuredStores(cache) {
  return count(cache.measuredStoreNodes) + ' / ' + count(cache.storeNodeIds.length);
}

function cacheCard(cache, labelNode, nodeNames) {
  return {
    id: cache.id,
    title: cache.name,
    href: '#caches?' + new URLSearchParams({ id: cache.id }),
    subtitle: cacheType(cache),
    status: stateInfo(replicationStates, cache.replication.state),
    filters: { mode: cacheMode(cache), scope: cacheScope(cache), primary: stateInfo(primaryStates, cache.primaryState)[0] },
    search: [cache.primaryNodeId, nodeNames.get(cache.primaryNodeId)],
    metric: cache.measuredStoreNodes,
    fields: [
      ['Primary node', cache.primaryNodeId ? labelNode(cache.primaryNodeId) : null],
      ['Primary state', badge(primaryStates, cache.primaryState)],
      ['Measured stores', measuredStores(cache), percentageOf(cache.measuredStoreNodes, cache.storeNodeIds.length)],
    ],
  };
}

function placementTable(nodes, labelNode) {
  const headings = ['Node', 'Placement', 'Observation', 'Entries', 'Durability', 'Pending', 'Blocked'];
  return ui('table', { class: 'cache-table cache-placement' }, [
    ui('caption', { class: 'screen-reader-only' }, 'Cache placement and per-node observations'),
    ui('thead', ui('tr', headings.map(label => ui('th', { scope: 'col', key: label }, label)))),
    ui('tbody', nodes.map(node => ui('tr', { key: node.nodeId }, [
      ui('th', { scope: 'row' }, labelNode(node.nodeId)),
      ui('td', ui('div', { class: 'cache-placement-tags' }, [
        node.primary && stateBadge('Primary', 'local'),
        node.store && stateBadge('Store'),
        !node.primary && !node.store && '—',
      ])),
      ui('td', [
        badge(observationStates, node.status),
        Number.isFinite(node.observedAt) && ui('span', { class: 'node-role' }, timestamp(node.observedAt)),
      ]),
      ui('td', { class: 'cache-number' }, node.store ? count(node.entryCount, 'Not measured') : 'Not a store'),
      ui('td', node.durable == null ? '—' : node.durable ? 'Durable' : 'Volatile'),
      ui('td', { class: 'cache-number' }, count(node.pendingEntries)),
      ui('td', { class: 'cache-number' }, count(node.blockedEntries)),
    ]))),
  ]);
}

function describeError(failure, fallback) {
  const messages = {
    invalid_cache_id: 'A valid cache ID is required.',
    cache_not_found: 'This cache was not found in the observed membership.',
    cache_observation_incomplete: 'The cache could not be located with the available node reports. Try refreshing.',
  };
  return failure.status === 401 ? '' : messages[failure.data?.error] ?? fallback;
}

export const CachesView = {
  initialize(props, { emit }) {
    const { get, inventory, detail, loadInventory, refreshDetail } = useManagementInventory(emit, 'caches', () => props.cacheId);
    const nodeNames = cell(new Map());
    const detailHeading = cell(null);
    const historyOpen = cell(false);

    function historyAction() {
      return ui('button', { type: 'button', class: 'data-button', 'aria-expanded': historyOpen.value, onClick: () => {
        historyOpen.value = !historyOpen.value;
        if (historyOpen.value) afterUpdate(() => document.getElementById('infrastructure-history-heading')?.scrollIntoView({ block: 'start' }));
      } }, historyOpen.value ? 'Close cache history' : 'Cache history');
    }

    function labelNode(nodeId) {
      return nodeLink({ nodeId, name: nodeNames.value.get(nodeId) });
    }

    onChangeOf(() => props.cacheId, id => {
      historyOpen.value = false;
      if (id == null) return;
      afterUpdate(() => {
        if (props.cacheId === id) detailHeading.value?.focus({ preventScroll: true });
      });
    }, { immediate: true });

    whenMounted(() => get('nodes/list').then(
      data => { nodeNames.value = new Map(data.nodes.map(node => [node.nodeId, node.name])); },
      () => { /* Cache records remain navigable by node ID without a name lookup. */ },
    ));

    function inventoryView() {
      const snapshot = inventory.data;
      const caches = snapshot?.caches ?? [];
      return [
        actionBar(snapshot && [
          ui('p', { class: 'inventory-count' }, count(caches.length) + (caches.length === 1 ? ' cache' : ' caches')),
          observation(snapshot.observedAt, 'Last observed'),
        ], [
          action('Refresh caches', 'Refreshing…', inventory.loading, loadInventory, true),
          historyAction(),
        ]),
        inventory.error && errorMessage(describeError(inventory.error, 'Could not load caches. Try refreshing.')),
        inventory.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(snapshot, labelNode, 'cache data'),
        caches.length ? ui(InventoryGrid, {
          label: 'Cache inventory', searchLabel: 'Search caches', statusLabel: 'Replication', metricLabel: 'Measured stores descending',
          filters: [['mode', 'Cache mode', 'All modes'], ['scope', 'Cache scope', 'All scopes'], ['primary', 'Primary state', 'All primary states']],
          items: caches.map(cache => cacheCard(cache, labelNode, nodeNames.value)),
        }) : ui('p', {
          class: 'data-empty', role: 'status',
        }, inventory.loading ? 'Loading caches…' : snapshot ? 'No caches observed.' : 'Cache inventory is unavailable.'),
      ];
    }

    function cacheSummary(cache) {
      const outbox = cache.replication;
      const unknown = outbox.state === 'not_applicable' ? '—' : 'Unavailable';
      return ui('div', { class: 'cache-summary-grid' }, [
        ui('section', { class: 'data-panel cache-section', 'aria-labelledby': 'cache-placement-heading' }, [
          ui('h3', { id: 'cache-placement-heading' }, 'Placement'),
          properties([
            ['Primary node', cache.primaryNodeId ? labelNode(cache.primaryNodeId) : null],
            ['Primary state', badge(primaryStates, cache.primaryState)],
            ['Primary term', count(cache.primaryTerm)],
            ['Measured stores', measuredStores(cache)],
          ]),
        ]),
        ui('section', { class: 'data-panel cache-section', 'aria-labelledby': 'cache-replication-heading' }, [
          ui('h3', { id: 'cache-replication-heading' }, 'Primary outbox'),
          properties([
            ['Replication state', badge(replicationStates, outbox.state)],
            ['Pending entries (includes blocked)', count(outbox.pendingEntries, unknown)],
            ['Blocked entries', count(outbox.blockedEntries, unknown)],
          ]),
        ]),
      ]);
    }

    function detailView() {
      const snapshot = detail.data;
      const cache = snapshot?.cache;
      return [
        actionBar(observation(snapshot?.observedAt, 'Last observed'), [
          actionLink('#caches', 'Back to caches'),
          action('Refresh details', 'Refreshing…', detail.loading, refreshDetail, true),
        ]),
        ui('div', { class: 'cache-detail-heading' }, [
          ui('h2', { bind: detailHeading, tabindex: '-1' }, cache?.name ?? 'Cache details'),
          cache && ui('p', { class: 'node-role' }, cacheType(cache)),
        ]),
        detail.error && errorMessage(describeError(detail.error, 'Could not load cache details. Try refreshing.')),
        detail.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
        partialNotice(detail.error?.data?.partial ? detail.error.data : snapshot, labelNode, 'cache data'),
        detail.loading && !snapshot && ui('p', { class: 'data-empty', role: 'status' }, 'Loading cache details…'),
        cache && ui(InfrastructureHistoryView, { key: cache.id, kind: 'CACHE', initialDetailId: cache.id, detail: true,
          onUnauthorized: () => emit('unauthorized') }),
        cache && cacheSummary(cache),
        cache && ui('section', { class: 'cache-node-section', 'aria-labelledby': 'cache-nodes-heading' }, [
          ui('h3', { id: 'cache-nodes-heading' }, 'Per-node observations'),
          cache.nodes.length ? tablePanel('Per-node observations table', placementTable(cache.nodes, labelNode))
            : ui('p', { class: 'data-empty' }, 'No node observations are available.'),
        ]),
      ];
    }

    return () => ui('div', { class: 'data-page' }, [
      ...(props.cacheId == null ? inventoryView() : detailView()),
      props.cacheId == null && historyOpen.value && ui(InfrastructureHistoryView, { kind: 'CACHE', onUnauthorized: () => emit('unauthorized') }),
    ]);
  },
};
