import { afterUpdate, cell, mutable, onChangeOf, selectValue, ui, whenMounted } from './management-dom.js';
import {
  action, actionBar, consumerTopicLabel, CopyConsumerTopic, count, errorMessage, listenerState, measurement, nodeName, observation, pageBanner,
  percentageOf, properties, socketAddress, stateBadge, timelineRefreshControl, timestamp, useManagementData,
} from './management-view.js';
import { gcHistory, NodeResourceHistoryView } from './node-resource-history-view.js';
import {
  historyWindow, timelineDateRange, timelineGraph, timelinePoints, TimelinePlot, timelineWindowSlider, useDetailTimeline,
} from './detail-timeline-view.js';
import { MaintenanceImpactView } from './maintenance-impact-view.js';

const fallbackPollMs = 10_000;
const workloadGroups = [
  { key: 'consumers', label: 'Consumers', unit: ' msg/s', description: 'Deliveries to this node · rolling 60 seconds', color: '#724399' },
  { key: 'http', label: 'HTTP servers', unit: ' req/s', description: 'Requests on active listeners · rolling 60 seconds', color: '#186390' },
  { key: 'tcp', label: 'TCP servers', unit: ' KiB/s', description: 'Read + written bytes · sampled listener counters', color: '#955519' },
];
function bytes(value) {
  if (!Number.isFinite(value)) return '—';
  for (const unit of ['B', 'KiB', 'MiB', 'GiB', 'TiB']) {
    if (value < 1024 || unit === 'TiB') return measurement(value, ' ' + unit);
    value /= 1024;
  }
}

function duration(value) {
  if (!Number.isFinite(value) || value < 0) return '—';
  let seconds = Math.floor(value / 1000);
  const parts = [];
  for (const [unit, size] of [['d', 86400], ['h', 3600], ['m', 60], ['s', 1]]) {
    if (seconds >= size) {
      parts.push(Math.floor(seconds / size) + unit);
      seconds %= size;
    }
  }
  return parts.join(' ') || '0s';
}

function endpoint(server) {
  const address = socketAddress(server.address);
  return address === '—' ? address : (server.tls ? 'https://' : 'http://') + address + (server.rootPath || '/');
}

function identity(node, health) {
  const runtime = health?.runtime;
  const status = {
    healthy: ['Healthy', 'good'], timeout: ['Timed out', 'warning'], unavailable: ['Unavailable', 'danger'],
  }[health?.status];
  const connection = {
    local: ['Local', 'local'], connected: ['Connected', 'good'], disconnected: ['Disconnected', 'danger'],
  }[node.communication];
  return ui('section', { class: 'data-panel node-identity', 'aria-labelledby': 'node-identity' }, [
    ui('div', { class: 'node-section-heading' }, [
      ui('h2', { id: 'node-identity' }, 'Node identity'),
      ui('div', { class: 'node-identity-status' }, [connection && stateBadge(...connection), status && stateBadge(...status)]),
    ]),
    properties([
      ['Node ID', node.nodeId],
      ['Role', node.role],
      ['Host', runtime?.hostName],
      ['Uptime', duration(runtime?.uptimeMs)],
      ['Started', Number.isFinite(runtime?.uptimeMs) && Number.isFinite(runtime?.observedAt)
        ? timestamp(runtime.observedAt - runtime.uptimeMs) : null],
      ['Last health check', timestamp(health?.checkedAt)],
      ['Probe time', measurement(health?.elapsedMs, ' ms')],
      ['Java', runtime?.javaVersion],
      ['Operating system', [runtime?.osName, runtime?.osArch].filter(Boolean).join(' · ') || null],
      ['Logical processors', count(runtime?.availableProcessors)],
    ]),
    ui('details', { class: 'node-network' }, [
      ui('summary', 'Network addresses'),
      properties([
        ['HTTP endpoint', node.httpEndpoint ? endpoint({ ...node.httpEndpoint, address: node.httpEndpoint }) : null],
        ['HTTP discovery server', node.httpDiscoveryServer ? 'Yes' : 'No'],
        ['Discovery address', socketAddress(node.discoveryAddress)],
        ['Communication address', socketAddress(node.communicationAddress)],
        ['Advertised addresses', node.addresses?.length ? node.addresses.join(', ') : null],
      ]),
    ]),
  ]);
}

function alive(server) {
  return server.state === 'listening' || server.state === 'stopping';
}

function bucketLabel(history) {
  const bucket = history?.buckets?.[0];
  if (!bucket) return '';
  const seconds = (bucket.toMs - bucket.fromMs) / 1000;
  return seconds % 60 === 0 ? seconds / 60 + ' min buckets' : seconds + ' s buckets';
}

function finestBucketMs(...settings) {
  const widths = settings.flatMap(source => source?.tiers ?? [])
    .map(tier => tier.resolutionSeconds * 1000)
    .filter(width => Number.isFinite(width) && width > 0);
  return widths.length ? Math.min(...widths) : fallbackPollMs;
}

function requestedRange() {
  const query = new URLSearchParams(location.hash.split('?', 2)[1]);
  const value = Number(query.get('range'));
  return [5, 15, 60].includes(value) ? value : 5;
}

function resourceId(group, row) {
  return group === 'consumers' ? row.topic : row.id;
}

export const NodeTimelineView = {  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const id = new URLSearchParams({ nodeId: props.nodeId });
    const detail = cell(null);
    const cluster = cell(null);
    const runtimeHistory = cell(null);
    const policy = cell(null);
    const workloads = cell(null);
    const workloadPolicy = cell(null);
    const workloadHistory = cell(null);
    const itemHistory = cell(null);
    const displayHistory = cell(false);
    const maintenanceRefresh = cell(0);
    const timelineWorkload = cell('http');
    const activeGroup = cell(workloadGroups[0].key);
    const selectedByGroup = mutable({});
    const errors = mutable({ detail: '', resources: '', workloads: '', workloadHistory: '', selection: '', clipboard: '' });
    const timelineInterval = selectValue(() => finestBucketMs(
      policy.value?.enabled ? policy.value.settings : null,
      workloadPolicy.value?.enabled ? workloadPolicy.value : null,
    ));
    const timeline = useDetailTimeline(signal, load, () => timelineInterval.value,
      { initialMinutes: requestedRange(), onPreset: setPresetUrl });
    const { refresh } = timeline;

    function recheck() {
      refresh.refresh();
      if (props.maintenanceOpen) maintenanceRefresh.value += 1;
    }


    const currentGroup = selectValue(() => workloadGroups.find(item => item.key === activeGroup.value));
    const currentSnapshot = selectValue(() => workloads.value?.[activeGroup.value]);
    const currentRows = selectValue(() => (activeGroup.value === 'consumers' ? currentSnapshot.value?.consumers : currentSnapshot.value?.servers) ?? []);
    const currentItem = selectValue(() => {
      const rows = currentRows.value;
      const group = activeGroup.value;
      return rows.find(item => resourceId(group, item) === selectedByGroup[group]) ?? rows.find(alive) ?? rows[0];
    });
    const selectedKey = selectValue(() => currentItem.value && resourceId(activeGroup.value, currentItem.value));

    function scopedQuery(settings, range) {
      const window = historyWindow(settings, range);
      if (!window) throw new RangeError('This range exceeds the configured bucket limit.');
      return new URLSearchParams({ nodeId: props.nodeId, ...window });
    }

    async function loadResourceHistory(requestSignal, range) {
      if (!policy.value) policy.value = await get('nodes/resource-history?' + id, requestSignal);
      if (!policy.value.enabled) return null;
      return get('nodes/resource-history?' + scopedQuery(policy.value.settings, range), requestSignal);
    }

    async function loadWorkloadHistory(requestSignal, range) {
      if (!workloadPolicy.value) workloadPolicy.value = await get('nodes/workload-history', requestSignal);
      if (!workloadPolicy.value.enabled) return null;
      return get('nodes/workload-history?' + scopedQuery(workloadPolicy.value, range), requestSignal);
    }

    function setPresetUrl(value) {
      const query = new URLSearchParams(location.hash.split('?', 2)[1]);
      query.set('range', String(value));
      history.replaceState(history.state, '', '#nodes?' + query);
    }

    const selectedHistoryKey = selectValue(() => currentItem.value?.historyKey);

    onChangeOf([timeline.applied, selectedKey, activeGroup, workloadPolicy, selectedHistoryKey],
      async ([range, key, group, capabilities, historyKey], _, cleanup) => {
      if (!range || !capabilities?.enabled || !key) return;
      const controller = new AbortController();
      cleanup(() => controller.abort());
      const requestSignal = AbortSignal.any([signal, controller.signal]);
      errors.selection = '';
      try {
        const params = scopedQuery(capabilities, range);
        params.set('kind', group.toUpperCase());
        params.set('key', key);
        if (historyKey) params.set('historyKey', historyKey);
        const result = await get('nodes/workload-history?' + params, requestSignal);
        if (!requestSignal.aborted) itemHistory.value = { result, range };
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) errors.selection = 'Could not refresh this resource’s history.';
      }
    }, { flush: 'post' });


    async function load(requestSignal, range, mode) {
      const unavailable = (key, label) => failure => {
        if (!requestSignal.aborted && failure.status !== 401) errors[key] = failure instanceof RangeError ? failure.message : label;
      };
      const detailRequest = get('nodes/detail?' + id, requestSignal).then(result => {
        if (requestSignal.aborted) return;
        errors.detail = '';
        detail.value = result;
      }).catch(failure => {
        const membershipLost = !requestSignal.aborted && (failure.status === 400 || failure.status === 404);
        if (membershipLost) detail.value = null;
        unavailable('detail', membershipLost ? 'This node is no longer in the observed membership.'
          : 'Could not refresh node details. Any displayed identity is from the previous observation.')(failure);
      });
      // Keep the visible node identity independent of telemetry and keep the three snapshots aligned.
      const workloadsRequest = get('nodes/workloads?' + id, requestSignal).then(result => {
        if (requestSignal.aborted) return;
        errors.workloads = '';
        workloads.value = result;
      }).catch(failure => {
        unavailable('workloads', 'Could not sample node workloads.')(failure);
      });
      const resourcesRequest = loadResourceHistory(requestSignal, range).then(result => {
        if (requestSignal.aborted) return;
        errors.resources = '';
        runtimeHistory.value = result;
      }).catch(unavailable('resources', 'Could not refresh CPU and RAM history. Any points shown are from the previous observation.'));
      const historyRequest = loadWorkloadHistory(requestSignal, range).then(result => {
        if (requestSignal.aborted) return;
        errors.workloadHistory = '';
        workloadHistory.value = result;
        if (mode === 'live' && result?.currentNodeId && result.currentNodeId !== props.nodeId) {
          emit('replace-node', result.currentNodeId, timeline.minutes.value);
        }
      }).catch(unavailable('workloadHistory', 'Could not refresh workload history. Any points shown are from the previous observation.'));
      await Promise.all([detailRequest, workloadsRequest, resourcesRequest, historyRequest]);
    }

    whenMounted(() => {
      refresh.refresh();
      get('cluster/topology').then(result => { if (!signal.aborted) cluster.value = result.clusterName; }).catch(() => {});
    });

    async function copyId() {
      try {
        await navigator.clipboard.writeText(props.nodeId);
        errors.clipboard = 'Node ID copied.';
      } catch {
        errors.clipboard = 'Could not copy automatically. Select the node ID in Node identity.';
      }
    }

    function activity() {
      const range = timeline.applied.value;
      const source = runtimeHistory.value?.source;
      const samplesUnavailable = policy.value?.enabled === false || source?.state === 'disabled';
      const gaugeBucket = bucketLabel(runtimeHistory.value);
      const workloadBucket = bucketLabel(workloadHistory.value);
      const group = workloadGroups.find(item => item.key === timelineWorkload.value);
      const gauge = (key, total) => range ? timelinePoints(runtimeHistory.value?.buckets, range, bucket => {
        const used = bucket.metrics[key];
        const limit = total && bucket.metrics[total];
        return used && {
          value: total ? percentageOf(used.average, limit?.average) : used.average,
          partial: used.partial || limit?.partial,
        };
      }) : [];
      const percent = value => measurement(value, '%');
      return ui('section', { class: 'data-panel detail-timeline', 'aria-labelledby': 'node-timeline-title' }, [
        ui('div', { class: 'node-section-heading' }, [
          ui('h2', { id: 'node-timeline-title' }, 'Node timeline'),
          timelineRefreshControl(refresh, timelineInterval.value),
        ]),
        errorMessage(errors.resources),
        errorMessage(errors.workloads),
        errorMessage(errors.workloadHistory),
        workloadPolicy.value?.enabled === false && ui('p', { class: 'data-notice', role: 'status' }, 'Workload history is disabled in Management.'),
        workloadHistory.value && ['disk_error', 'budget_rejected', 'poll_error'].includes(workloadHistory.value.collectionState)
          && ui('p', { class: 'data-notice data-warning', role: 'status' }, 'Workload collection is limited. Charts use committed samples.'),
        samplesUnavailable && ui('p', { class: 'data-notice', role: 'status' }, 'CPU and RAM history is disabled for this node.'),
        runtimeHistory.value && ['disk_error', 'budget_rejected', 'poll_error'].includes(runtimeHistory.value.collectionState)
          && ui('p', { class: 'data-notice data-warning', role: 'status' }, 'Resource collection is limited. Charts use committed samples.'),
        ui('div', { class: 'detail-timeline-graphs' }, [
          timelineGraph({ title: 'CPU utilization', range, format: percent, ceiling: 100, hint: gaugeBucket, series: [
            { label: 'JVM process', color: '#087966', points: gauge('JVM_CPU') },
            { label: 'Operating environment', color: '#186390', points: gauge('ENV_CPU') },
          ] }),
          timelineGraph({ title: 'Memory utilization', range, format: percent, ceiling: 100, hint: gaugeBucket, series: [
            { label: 'JVM heap / max', color: '#087966', points: gauge('HEAP_USED', 'HEAP_MAX') },
            { label: 'Environment RAM / total', color: '#186390', points: gauge('RAM_USED', 'RAM_TOTAL') },
          ] }),
          ui('div', { class: 'detail-timeline-graph' }, [
            ui('div', { class: 'node-timeline-ranges', role: 'group', 'aria-label': 'Timeline workload' },
              workloadGroups.map(item => ui('button', { type: 'button', key: item.key, class: 'data-button',
                'aria-pressed': timelineWorkload.value === item.key, onClick: () => { timelineWorkload.value = item.key; } }, item.label))),
            timelineGraph({ title: 'Workload rate', range, format: value => measurement(value, group.unit),
              hint: [group.description, workloadBucket].filter(Boolean).join(' · '),
              series: [{ label: group.label, color: group.color, points: range
                ? timelinePoints(workloadHistory.value?.buckets, range, bucket => bucket.rates[group.key.toUpperCase()]) : [] }],
            }),
          ]),
        ]),
        timelineWindowSlider(timeline, 'node-timeline-window'),
        ...timelineDateRange(timeline),
        source && ui('details', { class: 'history-details' }, [
          ui('summary', 'JVM GC pauses'),
          gcHistory(runtimeHistory.value.buckets, source, 'node-timeline-gc-heading'),
        ]),
        workloadHistory.value?.buckets.some(bucket => bucket.previousInstance)
          && ui('p', { class: 'observation' }, 'Workload charts include measurements from previous runs of this node.'),
        ui('p', { class: 'observation' }, 'Charts use stored bucket averages. Dashed lines mark partial values and gaps mark missing data.'),
      ]);
    }

    function inspect() {
      const group = currentGroup.value;
      const snapshot = currentSnapshot.value;
      const rows = currentRows.value;
      const consumers = group.key === 'consumers';
      const rowId = item => resourceId(group.key, item);
      const title = item => consumers ? item.topic : group.key === 'http' ? endpoint(item) : socketAddress(item.address);
      const selected = currentItem.value;
      const selectedTopic = consumers && selected ? consumerTopicLabel(selected.topic) : null;
      const groupButtons = ui('div', { class: 'node-timeline-ranges', role: 'group', 'aria-label': 'Workload type' },
        workloadGroups.map(item => ui('button', {
          key: item.key, type: 'button', class: 'data-button', 'aria-pressed': item.key === group.key,
          onClick: () => { activeGroup.value = item.key; },
        }, item.label)));
      const format = value => measurement(value, group.unit);
      const sample = itemHistory.value;
      const history = sample?.result;
      const selectedHistory = history?.key === selectedKey.value && history?.kind === group.key.toUpperCase() ? history : null;
      const points = selectedHistory ? timelinePoints(selectedHistory.buckets, sample.range, bucket => bucket.resource) : [];
      const resourceHint = [group.description, bucketLabel(selectedHistory)].filter(Boolean).join(' · ');
      const itemRate = points.findLast(point => Number.isFinite(point.value))?.value;
      const metadata = selected && (consumers ? [
        ['Registrations on this node', count(selected.registrationCount)],
        ['Received', count(selected.metrics?.receivedMessages)],
        ['Processed', count(selected.metrics?.processedMessages)],
        ['Errors', count(selected.metrics?.errorCount)],
        ['Average handler time', measurement(selected.metrics?.avgProcessingMs, ' ms')],
        ['In-flight handlers', count(selected.metrics?.inFlightHandlers)],
      ] : [
        ['State', listenerState(selected.state)],
        ['Kind', selected.kind?.replaceAll('_', ' ')],
        ['Started', timestamp(selected.startedAt)],
        ['TLS', selected.tls ? 'Yes' : 'No'],
        ['Errors', count(selected.errorCount)],
        ...(group.key === 'http' ? [
          ['Requests', count(selected.requests)],
          ['In-flight requests', count(selected.inFlightRequests)],
          ['Average response time', measurement(selected.avgResponseMs, ' ms')],
        ] : [
          ['Active connections', count(selected.activeConnections)],
          ['Bytes read', bytes(selected.bytesRead)],
          ['Bytes written', bytes(selected.bytesWritten)],
        ]),
      ]);
      const href = selected && (consumers ? '#consumers?' + new URLSearchParams({ topic: selected.topic })
        : '#' + group.key + '-servers?' + new URLSearchParams({ id: selected.id }));
      return ui('section', { class: 'node-workloads', 'aria-labelledby': 'node-workloads-title' }, [
        ui('div', { class: 'node-section-heading' }, [ui('h2', { id: 'node-workloads-title' }, 'Inspect a resource'), groupButtons]),
        errorMessage(errors.selection),
        snapshot?.partial && ui('p', { class: 'data-notice data-warning', role: 'status' }, 'The node did not report this workload.'),
        !snapshot && ui('p', { class: 'data-empty', role: 'status' }, errors.workloads ? 'Workload data is unavailable.' : 'Loading workloads…'),
        snapshot && !snapshot.partial && !selected && ui('p', { class: 'data-empty', role: 'status' },
          'No ' + group.label.toLowerCase() + ' reported on this node.'),
        selected && ui('div', { class: 'node-workloads-grid' }, [
          ui('div', { class: 'data-panel node-workloads-list' }, [
            ui('h3', group.label + ' · ' + rows.length),
            ui('ul', rows.map(item => {
              const id = rowId(item);
              const label = consumers ? consumerTopicLabel(item.topic) : null;
              return ui('li', { key: id, class: label && 'node-consumer-workload-row' }, [
                ui('button', {
                  type: 'button', class: 'node-workload-choice', 'aria-pressed': id === rowId(selected),
                  'aria-label': label ? item.topic : null, title: label ? item.topic : null,
                  onClick: () => { selectedByGroup[group.key] = id; },
                }, [label ?? ui('span', title(item)), !consumers && listenerState(item.state)]),
                label && ui(CopyConsumerTopic, { topic: item.topic }),
              ]);
            })),
          ]),
          ui('div', { class: 'data-panel node-workload-detail' }, [
            ui('div', { class: 'node-section-heading' }, [
              ui('h3', { 'aria-label': selectedTopic ? selected.topic : null }, selectedTopic ?? title(selected)),
              ui('a', { href }, 'Open full details'),
            ]),
            ui('p', { class: 'observation' }, [resourceHint, ' · ', ui('strong', format(itemRate))]),
            selectedHistory && ui(TimelinePlot, { series: [{ label: group.label, points, color: group.color }],
              range: sample.range, label: title(selected) + ' trend', format }),
            properties(metadata),
          ]),
        ]),
      ]);
    }

    return () => {
      const node = detail.value?.node;
      const health = detail.value?.health;
      return [
        pageBanner({ title: node ? nodeName(node) : 'Node details',
          description: node ? [node.role, cluster.value].filter(Boolean).join(' · ') || 'Node runtime and workload activity'
            : 'Node runtime and workload activity' }),
        ui('div', { class: 'data-page node-timeline-page' }, [
          actionBar(detail.value && observation(health?.checkedAt ?? detail.value.observedAt, 'Last health check'), [
            ui('a', { class: 'data-button', href: '#' + (props.returnTo ?? 'nodes'), 'data-return': '' },
              props.returnTo === 'overview' ? 'Back to Overview' : 'Back to Nodes'),
            node && action('Copy node ID', 'Copying…', false, copyId),
            node && ui('button', { type: 'button', class: 'data-button', 'aria-expanded': displayHistory.value,
              onClick: () => {
                displayHistory.value = !displayHistory.value;
                if (displayHistory.value) afterUpdate(() => document.getElementById('resource-history-heading')?.focus());
              },
            }, displayHistory.value ? 'Close resource history' : 'Resource history'),
            action('Recheck this node', 'Checking…', refresh.loading.value, recheck, true),
          ]),
          errors.clipboard && ui('p', { class: 'observation', role: 'status' }, errors.clipboard),
          errorMessage(errors.detail),
          !node && !errors.detail && ui('p', { class: 'data-empty', role: 'status' }, 'Loading node details…'),
          node && activity(),
          node && identity(node, health),
          node && ui(MaintenanceImpactView, {
            nodeId: props.nodeId, open: props.maintenanceOpen, refreshId: maintenanceRefresh.value,
            onToggle: open => emit('toggle-maintenance', open),
            onUnauthorized: () => emit('unauthorized'),
          }),
          node && inspect(),
          node && displayHistory.value && ui(NodeResourceHistoryView, { nodeId: props.nodeId, onUnauthorized: () => emit('unauthorized') }),
        ]),
      ];
    };
  },
};
