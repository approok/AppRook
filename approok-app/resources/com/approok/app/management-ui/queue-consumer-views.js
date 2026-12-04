import { afterUpdate, cell, onChangeOf, ui, whenMounted } from './management-dom.js';
import {
  action, actionBar, actionLink, consumerTopicLabel, CopyConsumerTopic, count, errorMessage, InventoryGrid, measurement, nodeLink, observation, partialNotice,
  percentageOf, properties, stateBadge, tablePanel, timestamp, useManagementInventory,
} from './management-view.js';
import { InfrastructureHistoryView, InfrastructureInstanceTimeline } from './infrastructure-history-view.js';
import { WorkloadDetailTimeline } from './detail-timeline-view.js';

const states = {
  ok: ['Reported', 'good'],
  active: ['Active', 'good'],
  partial: ['Partial', 'warning'],
  timeout: ['Timed out', 'warning'],
  unavailable: ['Unavailable', 'danger'],
  not_present: ['Queue absent', 'neutral'],
  not_member: ['Outside membership', 'neutral'],
};
const modes = { LOCAL: 'Local', REPLICATED: 'Replicated', PARTITIONED: 'Partitioned' };

function badge(state) {
  return stateBadge(...statusInfo(state));
}

const statusInfo = state => states[state] ?? ['Unknown', 'neutral'];
const queueMode = queue => modes[queue.mode] ?? queue.mode;
const queueScope = queue => queue.scope === 'node' ? 'Node scope' : 'Cluster scope';

function queueKind(queue) {
  return queue.kind === 'QueueWorker' ? 'Queue worker' : 'Queue cache';
}

function queueCard(queue, nodeDisplayName) {
  const worker = queue.kind === 'QueueWorker';
  const sourceId = queue.depthSourceNodeId;
  const sourceName = sourceId ? nodeDisplayName(sourceId) : null;
  return {
    status: statusInfo(queue.loadStatus),
    filters: { kind: queueKind(queue), mode: queueMode(queue), scope: queueScope(queue) },
    search: [sourceId, sourceName],
    metric: queue.depth,
    fields: [
      ['Depth', count(queue.depth), worker ? null : percentageOf(queue.depth, queue.capacity)],
      ...(worker ? [
        ['Waiting', count(queue.waiting)], ['Running', count(queue.running)],
        ['Completed', count(queue.completed)], ['Failed', count(queue.failed)],
      ] : [['Capacity', queue.capacity === null ? 'Unlimited' : count(queue.capacity)]]),
      ['Depth source', sourceId ? nodeLink({ nodeId: sourceId, name: sourceName }) : null],
    ],
  };
}

function consumerCard(consumer, nodeDisplayName) {
  const titleContent = consumerTopicLabel(consumer.topic);
  return {
    titleContent,
    action: titleContent && ui(CopyConsumerTopic, { topic: consumer.topic }),
    status: statusInfo(consumer.status),
    filters: { node: consumer.nodeIds.map(id => ({ value: id, label: nodeDisplayName(id) })) },
    metric: consumer.metrics?.messagesPerSecond,
    fields: [
      ['Active nodes', count(consumer.activeNodeCount) + ' / ' + count(consumer.nodeIds.length)],
      ['Registrations', count(consumer.registrationCount)],
      ['Received', count(consumer.metrics?.receivedMessages)],
      ['Message rate', measurement(consumer.metrics?.messagesPerSecond, '/s')],
      ['Errors', count(consumer.metrics?.errorCount)],
    ],
  };
}

function table(label, headings, rows) {
  return tablePanel(label + ' table', ui('table', { class: 'resource-table' }, [
    ui('caption', { class: 'screen-reader-only' }, label),
    ui('thead', ui('tr', headings.map(heading => ui('th', { scope: 'col', key: heading }, heading)))),
    ui('tbody', rows),
  ]));
}

function panel(id, title, children) {
  return ui('section', { class: 'data-panel resource-panel', 'aria-labelledby': id }, [
    ui('h3', { id }, title),
    ...children,
  ]);
}

function renderQueueDetails(queue, labelNode) {
  const worker = queue.kind === 'QueueWorker';
  const node = id => id ? labelNode(id) : null;
  return [
    ui('div', { class: 'resource-detail-grid' }, [
      panel('queue-load', 'Queue load', [
        properties([
          ['Load status', badge(queue.loadStatus)],
          ['Depth', count(queue.depth)],
          ['Waiting', count(queue.waiting)],
          ['Depth source', node(queue.depthSourceNodeId)],
          ...(worker ? [
            ['Running', count(queue.running)],
            ['Completed', count(queue.completed)],
            ['Failed', count(queue.failed)],
          ] : []),
        ]),
      ]),
      worker ? panel('queue-worker', 'Worker settings', [
        properties([
          ['Worker node', node(queue.nodeId)],
          ['Backing cache', queue.backingCacheName],
          ['Parallelism', count(queue.parallelism)],
          ['Poll interval', measurement(queue.pollIntervalMs, ' ms')],
          ['Execution timeout', queue.executionTimeoutMs === 0 ? 'Disabled' : measurement(queue.executionTimeoutMs, ' ms')],
        ]),
      ]) : panel('queue-cache', 'Cache placement', [
        properties([
          ['Capacity', queue.capacity === null ? 'Unlimited' : count(queue.capacity)],
          ['Overflow policy', queue.overflowPolicy],
          ['Primary node', node(queue.primaryNodeId)],
          ['Store nodes', count(queue.storeNodeIds.length)],
        ]),
      ]),
    ]),
    !worker && ui('section', { class: 'resource-section', 'aria-labelledby': 'queue-stores' }, [
      ui('h3', { id: 'queue-stores' }, 'Per-node store observations'),
      queue.nodes.length ? table('Queue store observations', ['Node', 'Placement', 'Observation', 'Depth', 'Observed'], queue.nodes.map(sample =>
        ui('tr', { key: sample.nodeId }, [
          ui('th', { scope: 'row' }, labelNode(sample.nodeId)),
          ui('td', { class: 'resource-tags' }, [
            sample.store && stateBadge('Store'),
            sample.nodeId === queue.primaryNodeId && stateBadge('Primary', 'local'),
            !sample.store && sample.nodeId !== queue.primaryNodeId && '—',
          ]),
          ui('td', badge(sample.status)),
          ui('td', { class: 'resource-number' }, sample.store ? count(sample.depth, 'Not measured') : 'Not a store'),
          ui('td', timestamp(sample.observedAt)),
        ]))) : ui('p', { class: 'data-empty' }, 'No store observations are available.'),
    ]),
  ];
}

function trafficFields(metrics) {
  return [
    ['Received', count(metrics?.receivedMessages)],
    ['Processed', count(metrics?.processedMessages)],
    ['In flight', count(metrics?.inFlightHandlers)],
    ['Errors', count(metrics?.errorCount)],
    ['Message rate', measurement(metrics?.messagesPerSecond, '/s')],
    ['Messages in window', count(metrics?.messagesInWindow)],
    ['Rate window', measurement(metrics?.rateWindowSeconds, ' s')],
  ];
}

function timingFields(metrics) {
  return [
    ['Average handler time', measurement(metrics?.avgProcessingMs, ' ms')],
    ['Maximum handler time', measurement(metrics?.maxProcessingMs, ' ms')],
    ['Reply attempts', count(metrics?.replyCount)],
    ['Average reply time', measurement(metrics?.avgReplyMs, ' ms')],
  ];
}

function registrationDetails(registration) {
  return ui('details', { class: 'resource-registration', key: registration.consumerId }, [
    ui('summary', registration.consumerId),
    properties([
      ['Registered', timestamp(registration.registeredAt)],
      ...trafficFields(registration.metrics),
      ...timingFields(registration.metrics),
    ]),
  ]);
}

function renderConsumerDetails(consumer, labelNode, nodeDisplayName) {
  const firstNode = consumer.nodes.find(node => node.metrics) ?? consumer.nodes[0];
  return [
    ui('div', { class: 'resource-detail-grid' }, [
      panel('consumer-traffic', 'Observed traffic', [
        properties([
          ['Active nodes', count(consumer.activeNodeCount) + ' / ' + count(consumer.nodeIds.length)],
          ['Registrations', count(consumer.registrationCount)],
          ...trafficFields(consumer.metrics),
        ]),
      ]),
      panel('consumer-timing', 'Observed timing', [properties(timingFields(consumer.metrics))]),
    ]),
    ui('section', { class: 'resource-section', 'aria-labelledby': 'consumer-nodes' }, [
      ui('h3', { id: 'consumer-nodes' }, 'Nodes and registrations'),
      ...consumer.nodes.map(node => ui('details', {
        class: 'data-panel resource-node', key: node.nodeId, open: node.nodeId === firstNode?.nodeId,
      }, [
        ui('summary', [
          ui('span', nodeDisplayName(node.nodeId, node.name)),
          badge(node.status),
        ]),
        ui('div', { class: 'resource-node-body' }, [
          ui('div', { class: 'resource-node-header' }, [
            labelNode(node.nodeId, node.name, 'Open node details'),
            observation(node.observedAt),
          ]),
          node.metrics ? properties([...trafficFields(node.metrics), ...timingFields(node.metrics)])
            : ui('p', { class: 'data-empty' }, 'No metrics are available for this node.'),
          node.registrations.length && ui('div', { class: 'resource-registration-list' }, [
            ui('h4', 'Registrations'),
            ...node.registrations.map(registrationDetails),
          ]),
        ]),
      ])),
      !consumer.nodes.length && ui('p', { class: 'data-empty' }, 'No node bindings are available.'),
    ]),
  ];
}

function readView(config) {
  return {
    initialize(props, { emit }) {
      const { get, inventory, detail, loadInventory, refreshDetail } =
        useManagementInventory(emit, config.path, () => props.selected, config.parameter);
      const names = cell(new Map());
      const detailHeading = cell(null);
      const historyOpen = cell(false);
      function historyAction() {
        return ui('button', { type: 'button', class: 'data-button', 'aria-expanded': historyOpen.value, onClick: () => {
          historyOpen.value = !historyOpen.value;
          if (historyOpen.value) afterUpdate(() => document.getElementById('infrastructure-history-heading')?.scrollIntoView({ block: 'start' }));
        } }, historyOpen.value ? 'Close queue history' : 'Queue history');
      }
      const nodeDisplayName = (id, name) => name || names.value.get(id) || id;
      const labelNode = (id, name, label) => nodeLink({ nodeId: id, name: label || nodeDisplayName(id, name) });

      whenMounted(() => get('nodes/list').then(
        data => { names.value = new Map(data.nodes.map(node => [node.nodeId, node.name])); },
        () => {}, // Node IDs remain visible when the name lookup fails.
      ));
      onChangeOf(() => props.selected, id => {
        historyOpen.value = false;
        if (id != null) afterUpdate(() => {
          if (props.selected === id) detailHeading.value?.focus({ preventScroll: true });
        });
      }, { immediate: true });

      function error(failure) {
        if (failure?.status === 401 || !failure) return null;
        return errorMessage(config.errors[failure.data?.error] ?? config.fallbackError);
      }

      function inventoryView() {
        const snapshot = inventory.data;
        const items = snapshot?.[config.path] ?? [];
        return [
          actionBar(snapshot && [
            ui('p', { class: 'inventory-count' }, count(items.length) + ' ' + (items.length === 1 ? config.singular : config.plural)),
            observation(snapshot.observedAt, 'Last observed'),
          ], [
            action('Refresh ' + config.label, 'Refreshing…', inventory.loading, loadInventory, true),
            config.path === 'queues' && historyAction(),
          ]),
          error(inventory.error),
          inventory.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
          partialNotice(snapshot, labelNode, config.subject),
          items.length ? ui(InventoryGrid, {
            label: config.inventoryTitle, searchLabel: config.searchLabel, statusLabel: config.statusLabel,
            filters: config.filters, metricLabel: config.metricLabel,
            items: items.map(item => {
              const id = item[config.parameter];
              return {
                id,
                title: config.title(item),
                href: '#' + config.path + '?' + config.parameter + '=' + encodeURIComponent(id),
                subtitle: config.subtitle?.(item),
                ...config.card(item, nodeDisplayName),
              };
            }),
          }) : ui('p', { class: 'data-empty', role: 'status' },
            inventory.loading ? 'Loading ' + config.label + '…'
              : snapshot ? 'No ' + config.plural + ' observed.' : 'The inventory is unavailable.'),
        ];
      }

      function detailView() {
        const snapshot = detail.data;
        const item = snapshot?.[config.record];
        const topicLabel = item && config.path === 'consumers' ? consumerTopicLabel(item.topic) : null;
        const heading = ui('h2', { bind: detailHeading, tabindex: '-1', 'aria-label': topicLabel ? item.topic : null },
          topicLabel ?? (item ? config.title(item) : config.detailTitle));
        const unauthorized = () => emit('unauthorized');
        return [
          actionBar(observation(item?.observedAt ?? snapshot?.observedAt, 'Last observed'), [
            actionLink('#' + config.path, 'Back to ' + config.label),
            action('Refresh details', 'Refreshing…', detail.loading, refreshDetail, true),
          ]),
          ui('div', { class: 'resource-detail-heading' }, [
            topicLabel ? ui('div', { class: 'resource-topic-heading' }, [
              heading, ui(CopyConsumerTopic, { key: item.topic, topic: item.topic }),
            ]) : heading,
            item && config.subtitle && ui('p', { class: 'node-role' }, config.subtitle(item)),
            item && config.status && config.status(item),
          ]),
          error(detail.error),
          detail.error && snapshot && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
          partialNotice(detail.error?.data?.partial ? detail.error.data : snapshot, labelNode, config.subject),
          detail.loading && !snapshot && ui('p', { class: 'data-empty', role: 'status' }, 'Loading details…'),
          item && (config.path === 'consumers' ? ui(WorkloadDetailTimeline, {
            key: 'consumer:' + item.topic, kind: 'CONSUMERS', resourceKey: item.topic,
            sources: item.nodes.map(node => ({ nodeId: node.nodeId, name: nodeDisplayName(node.nodeId, node.name) })),
            onUnauthorized: unauthorized,
          }) : item.kind === 'QueueCache' ? ui(InfrastructureHistoryView, {
            key: 'queue:' + item.id, kind: 'QUEUE', initialDetailId: item.id, detail: true, capacity: item.capacity,
            onUnauthorized: unauthorized,
          }) : ui(InfrastructureInstanceTimeline, {
            key: 'worker:' + item.id, kind: 'QUEUE', workerId: item.id, nodeId: item.nodeId, instanceId: item.instanceId,
            onUnauthorized: unauthorized,
          })),
          item && config.details(item, labelNode, nodeDisplayName),
        ];
      }

      return () => ui('div', { class: 'data-page' }, [
        ...(props.selected == null ? inventoryView() : detailView()),
        props.selected == null && historyOpen.value && ui(InfrastructureHistoryView, { kind: 'QUEUE', onUnauthorized: () => emit('unauthorized') }),
      ]);
    },
  };
}

export const QueuesView = readView({
  path: 'queues', parameter: 'id', record: 'queue', label: 'queues', singular: 'queue', plural: 'queues',
  inventoryTitle: 'Queue inventory', detailTitle: 'Queue details', subject: 'queue data',
  title: queue => queue.name,
  subtitle: queue => [queueKind(queue), queueMode(queue), queueScope(queue)].join(' · '),
  searchLabel: 'Search queues', statusLabel: 'Load status', metricLabel: 'Depth descending',
  filters: [['kind', 'Queue kind', 'All kinds'], ['mode', 'Queue mode', 'All modes'], ['scope', 'Queue scope', 'All scopes']],
  card: queueCard,
  details: renderQueueDetails,
  errors: {
    invalid_queue_id: 'A valid queue ID is required.',
    queue_not_found: 'This queue was not found in the observed membership.',
    queue_observation_incomplete: 'The queue could not be located with the available node reports. Try refreshing.',
  },
  fallbackError: 'Could not load the queue observation. Try refreshing.',
});

export const ConsumersView = readView({
  path: 'consumers', parameter: 'topic', record: 'consumer', label: 'consumers', singular: 'topic', plural: 'topics',
  inventoryTitle: 'Consumer topic inventory', detailTitle: 'Consumer topic details', subject: 'consumer data',
  title: consumer => consumer.topic || '(Empty topic)',
  status: consumer => badge(consumer.status),
  searchLabel: 'Search topics', statusLabel: 'Status', metricLabel: 'Message rate descending',
  filters: [['node', 'Node', 'All nodes']],
  card: consumerCard,
  details: renderConsumerDetails,
  errors: {
    topic_required: 'A consumer topic is required.',
    consumer_not_found: 'This consumer topic was not found in the observed membership.',
    consumer_observation_incomplete: 'The consumer topic could not be located with the available node reports. Try refreshing.',
  },
  fallbackError: 'Could not load the consumer observation. Try refreshing.',
});
