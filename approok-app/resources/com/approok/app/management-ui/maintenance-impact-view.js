import { cell, onChangeOf, ui } from './management-dom.js';
import {
  action, consumerTopicLabel, CopyConsumerTopic, count, errorMessage, nodeLink, observation, properties, timestamp, useManagementData,
} from './management-view.js';

const sectionNames = {
  gateway: 'Gateway routes', gateway_routes: 'Gateway routes', gatewayRoutes: 'Gateway routes',
  consumer: 'EventBus consumers', consumers: 'EventBus consumers', queues: 'Queues and workers', caches: 'Caches',
};
const unknown = 'Unknown';

function label(code) {
  return code ? String(code).replaceAll('_', ' ').replace(/^[a-z]/, char => char.toUpperCase()) : unknown;
}

function when(value) {
  return Number.isFinite(value) ? timestamp(value) : null;
}

function observedAlternatives(nodes) {
  return nodes?.length ? ui('ul', { class: 'maintenance-impact-issues' }, nodes.map(node =>
    ui('li', { key: node.nodeId }, [
      nodeLink({ nodeId: node.nodeId }), ' · ', label(node.communication), ' · ',
      count(node.registrationCount, unknown) + ' registrations', ' · ',
      when(node.observedAt) ? 'Observed ' + when(node.observedAt) : 'Observation time unknown',
    ]))) : 'None observed';
}

function reasonText(reasons) {
  return reasons?.length ? ui('p', { class: 'observation' }, reasons.map(label).join(' · ')) : null;
}

function links(ids, empty = 'None observed') {
  if (!Array.isArray(ids)) return unknown;
  return ids.length ? ids.map((nodeId, index) => [index ? ' · ' : '', nodeLink({ nodeId })]) : empty;
}

function alternatives(ids, incomplete) {
  return Array.isArray(ids) && !incomplete ? count(new Set(ids).size) : unknown;
}

function item(key, title, entries, reasons) {
  return ui('article', { key, class: 'data-panel maintenance-impact-item' }, [
    ui('h4', title), reasonText(reasons), properties(entries),
  ]);
}

function section(title, rows, message) {
  return ui('section', { class: 'maintenance-impact-section', 'aria-label': title }, [
    ui('h3', title), rows.length ? rows : ui('p', { class: 'data-empty' }, message),
  ]);
}

function gateways(snapshot) {
  const rows = snapshot.gatewayRoutes.map(gateway => ui('details', {
    key: gateway.gatewayNodeId, class: 'data-panel maintenance-impact-item', open: true,
  }, [
    ui('summary', [gateway.gatewayName || gateway.gatewayNodeId, ' · ', label(gateway.status)]),
    ui('div', { class: 'maintenance-impact-gateway' }, [
      properties([
        ['Gateway node', nodeLink({ nodeId: gateway.gatewayNodeId })],
        ['Observed', when(gateway.observedAt) ?? unknown],
        ['Catalog observed', when(gateway.catalogObservedAt) ?? unknown],
        ['Ingress on selected node', gateway.gatewayNodeId === snapshot.nodeId ? 'Yes' : 'No'],
      ]),
      reasonText(gateway.reasons),
      gateway.routes?.length ? gateway.routes.map(route => {
        const method = route.method ?? 'Other methods';
        const incomplete = Boolean(gateway.reasons?.length || route.reasons?.length);
        const title = method + ' ' + route.path;
        return item([method, route.path, route.match].join(' '), title, [
          ['Match', label(route.match)],
          ...(route.method == null && route.excludedMethods?.length ? [['Excluded methods', route.excludedMethods.join(', ')]] : []),
          ['Selected node role', label(route.selectedRole)],
          ['Selected node state', label(route.selectedState)],
          ['Remaining ready nodes', alternatives(route.remainingReadyNodeIds, incomplete)],
          ['Observed ready targets', links(route.remainingReadyNodeIds)],
          ['Recovery probes', links(route.probeEligibleNodeIds)],
        ], route.reasons);
      }) : ui('p', { class: 'data-empty' }, 'No matching routes were reported by this gateway.'),
    ]),
  ]));
  return section('Gateway routes', rows, 'No gateway route observations are available.');
}

function consumers(snapshot) {
  const incomplete = snapshot.issues.some(issue => sectionNames[issue.section] === 'EventBus consumers');
  const localScope = consumer => consumer.scope?.toLowerCase() === 'local';
  const renderConsumer = consumer => {
    const topic = consumerTopicLabel(consumer.topic);
    const stateUnknown = incomplete || Boolean(consumer.reasons?.length);
    return item(consumer.topic + ' ' + (consumer.scope ?? ''), topic ? [
      topic, ui(CopyConsumerTopic, { topic: consumer.topic }),
    ] : consumer.topic, [
      ['Scope', label(consumer.scope)],
      ['Status', label(consumer.status)],
      ['Observed', when(consumer.observedAt) ?? unknown],
      ['Registrations on selected node', count(consumer.selectedRegistrationCount, unknown)],
      ['In-flight handlers on selected node', count(consumer.selectedInFlightHandlers, unknown)],
      ...(!localScope(consumer) ? [
        ['Other active nodes', alternatives(consumer.activeAlternativeNodeIds, stateUnknown)],
        ['Observed active alternatives', links(consumer.activeAlternativeNodeIds)],
        ['Alternatives reachable from Management', links(consumer.clusterReachableAlternativeNodeIds)],
      ] : []),
      ['Alternative node reports', observedAlternatives(consumer.alternativeNodes)],
    ], consumer.reasons);
  };
  const cluster = snapshot.consumers.filter(consumer => !localScope(consumer));
  const local = snapshot.consumers.filter(localScope);
  return section('EventBus consumers', [
    ...cluster.map(renderConsumer),
    local.length ? ui('div', { class: 'maintenance-impact-section', role: 'group', 'aria-label': 'Local topics' }, [
      ui('h4', 'Local topics'), ...local.map(renderConsumer),
    ]) : null,
  ].filter(Boolean), 'No consumer topics were reported for this node.');
}

function queues(snapshot) {
  const loadOwners = new Map();
  for (const queue of snapshot.queues) {
    if (queue.loadId && !loadOwners.has(queue.loadId) && (Number.isFinite(queue.waiting) || Number.isFinite(queue.running))) {
      loadOwners.set(queue.loadId, queue);
    }
  }
  return section('Queues and workers', snapshot.queues.map(queue => {
    const worker = queue.kind === 'QueueWorker';
    const owner = loadOwners.get(queue.loadId);
    const shared = owner && owner !== queue;
    const loadObservedAt = queue.depthSourceNodeId ? queue.loadObservedAt ?? (worker ? null : queue.observedAt) : null;
    return item(queue.id, queue.name, [
      ['Kind', queue.kind], ['Scope', label(queue.scope)],
      ...(worker || !queue.depthSourceNodeId ? [[worker ? 'Worker observed' : 'Observed', when(queue.observedAt) ?? unknown]] : []),
      ['Selected node roles', queue.roles?.map(label).join(', ') || unknown],
      ['Primary node', queue.primaryNodeId ? links([queue.primaryNodeId]) : unknown],
      ['Store nodes', links(queue.storeNodeIds)],
      ...(shared ? [['Store load', 'Shared with ' + owner.name]] : [
        ['Store load source', queue.depthSourceNodeId ? links([queue.depthSourceNodeId]) : unknown],
        ['Store load observed', when(loadObservedAt) ?? unknown],
        ['Waiting in store', count(queue.waiting, unknown)], ['Running in store', count(queue.running, unknown)],
      ]),
      ...(queue.workerNodeId ? [
        ['Worker node', links([queue.workerNodeId])], ['Backing cache', queue.backingCacheName ?? unknown],
        ['Completed by worker', count(queue.completed, unknown)], ['Failed on worker', count(queue.failed, unknown)],
      ] : []),
    ], queue.reasons);
  }), 'No queues or workers were reported for this node.');
}

function caches(snapshot) {
  return section('Caches', snapshot.caches.map(cache => item(cache.id, cache.name, [
    ['Mode', label(cache.mode)], ['Scope', label(cache.scope)], ['Observed', when(cache.observedAt) ?? unknown],
    ['Selected node roles', cache.roles?.map(label).join(', ') || unknown],
    ['Primary node', cache.primaryNodeId ? links([cache.primaryNodeId]) : unknown],
    ['Primary state', label(cache.primaryState)], ['Primary term', count(cache.primaryTerm, unknown)],
    ['Store nodes', links(cache.storeNodeIds)],
    ['Remaining observed stores', links(cache.remainingObservedStoreNodeIds)],
    ['Entries on selected node', count(cache.entryCount, unknown)],
    ['Replication state', label(cache.replication?.state)],
    ['Pending replication', count(cache.replication?.pendingEntries, unknown)],
    ['Blocked replication', count(cache.replication?.blockedEntries, unknown)],
  ], cache.reasons)), 'No cache placements were reported for this node.');
}

function observations(snapshot) {
  const { queriedAt, partial, issues } = snapshot;
  if (!partial && !issues.length) return null;
  return ui('div', { class: 'data-notice data-warning', role: 'status' }, [
    ui('p', 'Some observations are incomplete. Available observations are shown below.'),
    issues.length ? ui('ul', { class: 'maintenance-impact-issues' }, issues.map((issue, index) =>
      ui('li', { key: index }, [
        sectionNames[issue.section] ?? label(issue.section), ' · ',
        issue.nodeId ? nodeLink({ nodeId: issue.nodeId }) : 'Source unknown', ' · ', label(issue.reason), ' · ',
        when(issue.observedAt) ? 'Last observed ' + when(issue.observedAt) : 'Queried ' + (when(queriedAt) ?? unknown),
      ]))) : null,
  ]);
}

export const MaintenanceImpactView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const snapshot = cell(null);
    const busy = cell(false);
    const failure = cell('');
    const refresh = cell(0);

    onChangeOf([() => props.open, () => props.nodeId, () => props.refreshId, refresh],
      async ([open, nodeId], [, previousNodeId], cleanup) => {
        if (!open || previousNodeId !== nodeId) snapshot.value = null;
        failure.value = '';
        busy.value = open;
        if (!open) return;

        const request = new AbortController();
        cleanup(() => request.abort());
        const requestSignal = AbortSignal.any([signal, request.signal]);
        try {
          const result = await get('nodes/maintenance-impact?' + new URLSearchParams({ nodeId }), requestSignal);
          if (requestSignal.aborted) return;
          if (result.nodeId !== nodeId || ![result.issues, result.gatewayRoutes, result.consumers, result.queues, result.caches].every(Array.isArray)) {
            throw new Error('Unexpected maintenance observation');
          }
          snapshot.value = result;
        } catch (error) {
          if (requestSignal.aborted || error.status === 401) return;
          if (error.status === 404) snapshot.value = null;
          failure.value = error.status === 404 ? 'This node is no longer in the observed membership.'
            : 'Could not refresh maintenance impact.';
        } finally {
          if (!requestSignal.aborted) busy.value = false;
        }
      }, { immediate: true });

    return () => ui('section', { class: 'data-panel maintenance-impact', 'aria-labelledby': 'maintenance-impact-title' }, [
      ui('div', { class: 'node-section-heading' }, [
        ui('h2', { id: 'maintenance-impact-title' }, 'Maintenance impact'),
        ui('button', { type: 'button', class: 'data-button', 'aria-expanded': props.open,
          'aria-controls': 'maintenance-impact-body', onClick: () => emit('toggle', !props.open),
        }, props.open ? 'Close preview' : 'Preview impact'),
      ]),
      ui('div', { id: 'maintenance-impact-body', class: 'maintenance-impact-body', hidden: !props.open }, props.open && [
        ui('div', { class: 'node-section-heading' }, [
          snapshot.value && observation(snapshot.value.queriedAt, 'Queried'),
          action('Refresh preview', 'Refreshing…', busy.value, () => { refresh.value += 1; }),
        ]),
        ui('p', { class: 'observation' }, 'Read-only preview of the routes, consumers, queues, and caches observed for this node.'),
        busy.value && ui('p', { class: 'data-empty', role: 'status' }, 'Observing maintenance impact…'),
        errorMessage(failure.value),
        failure.value && snapshot.value && ui('p', { class: 'observation' }, 'Showing the previous observation.'),
        snapshot.value && [
          observations(snapshot.value),
          gateways(snapshot.value),
          consumers(snapshot.value),
          queues(snapshot.value),
          caches(snapshot.value),
        ],
      ]),
    ]);
  },
};
