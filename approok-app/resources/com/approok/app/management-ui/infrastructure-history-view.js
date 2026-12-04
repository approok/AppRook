import { cell, mutable, selectValue, ui, whenMounted } from './management-dom.js';
import { count, errorMessage, tablePanel, timelineRefreshControl, useManagementData, useTimelineRefresh } from './management-view.js';
import { HistoryChart } from './traffic-history-view.js';
import { historyWindow, timelineControls, timelineGraph, timelinePoints, useDetailTimeline } from './detail-timeline-view.js';

const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 });
const utc = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric', hour: '2-digit',
  minute: '2-digit', second: '2-digit' });
const asInput = ms => new Date(ms).toISOString().slice(0, 19);
const time = ms => Number.isFinite(ms) ? ui('time', { datetime: new Date(ms).toISOString() }, utc.format(ms) + ' UTC') : '—';
const widthLabel = seconds => seconds % 3600 === 0 ? seconds / 3600 + ' h' : seconds % 60 === 0 ? seconds / 60 + ' min' : seconds + ' s';
const placements = { LOCAL: 'Local', PRIMARY: 'Ready primary', REPLICA: 'Replica', PARTITION: 'Partition store',
  STORE: 'Store · role unconfirmed', CALLER: 'Operation caller' };
const metrics = {
  QUEUE_WAITING: ['Waiting records', 'records'],
  QUEUE_ENQUEUE_PER_SECOND: ['Enqueued records', 'records/s'],
  QUEUE_DEQUEUE_PER_SECOND: ['Dequeued records', 'records/s'],
  CACHE_ENTRIES: ['Stored records', 'records'],
  CACHE_PENDING: ['Pending replication operations', 'operations'],
  CACHE_READS_PER_SECOND: ['Cache reads', 'ops/s'],
  CACHE_WRITES_PER_SECOND: ['Cache writes', 'ops/s'],
};

function detailId(resource) {
  return resource.placement === 'LOCAL' || resource.mode === 'LOCAL'
    ? 'LOCAL:' + resource.nodeId + ':' + resource.name : resource.mode + ':' + resource.name;
}
function field(label, control) { return ui('label', { class: 'history-field' }, [ui('span', label), control]); }
function select(value, options, change) {
  return ui('select', { value, onChange: event => change(event.target.value) },
    options.map(([id, label]) => ui('option', { key: id, value: id }, label)));
}

function graph(buckets, metric) {
  const [name, unit] = metrics[metric];
  const points = buckets.map(bucket => {
    const reading = bucket.metrics[metric];
    return { amount: reading?.average, status: !reading ? 'missing' : reading.partial ? 'partial' : 'reported' };
  });
  return ui('div', { class: 'performance-plot' }, [
    ui('h3', name + ' (' + unit + ')'),
    points.some(point => point.amount != null)
      ? ui(HistoryChart, { points, metric, label: name + ' per UTC bucket', format: value => number.format(value) })
      : ui('p', { class: 'data-empty' }, 'No measurements in this range.'),
    bucketTable(buckets, metric),
  ]);
}

function bucketTable(buckets, metric) {
  const [name, unit] = metrics[metric];
  return tablePanel(name + ' by bucket', ui('table', { class: 'resource-table infrastructure-table' }, [
    ui('caption', { class: 'screen-reader-only' }, name + ' (' + unit + ')'),
    ui('thead', ui('tr', ['Start (UTC)', 'Average', 'Peak', 'Last value', 'Samples', 'Coverage'].map(
      title => ui('th', { scope: 'col' }, title)))),
    ui('tbody', buckets.slice().reverse().map(bucket => {
      const value = bucket.metrics[metric];
      const coverage = !value ? 'missing' : value.partial ? 'partial' : 'observed';
      return ui('tr', { key: bucket.fromMs, 'data-coverage': coverage }, [
        ui('th', { scope: 'row' }, time(bucket.fromMs)),
        ui('td', value ? number.format(value.average) : '—'), ui('td', value ? count(value.peak) : '—'),
        ui('td', value ? [count(value.last), ui('div', { class: 'observation' }, time(value.measuredAt))] : '—'),
        ui('td', value ? count(value.count) : '—'),
        ui('td', coverage[0].toUpperCase() + coverage.slice(1)),
      ]);
    })),
  ]));
}

const InfrastructureHistoryInventory = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const policy = cell(null);
    const result = cell(null);
    const filters = mutable({ node: '', resource: '', from: '', to: '', width: '', error: '' });
    const refresh = useTimelineRefresh(signal, load, () => policy.value?.enabled ? Math.max(2000, policy.value.settings.pollIntervalMs) : 0);
    let catalogueAt = 0;
    let offset = 0;

    function choices() {
      return (policy.value?.resources ?? []).filter(choice => !['CALLER', 'WORKER'].includes(choice.resource.placement) &&
        (!filters.node || choice.resource.nodeId === filters.node));
    }
    function pick() {
      if (choices().some(choice => choice.resource.id === filters.resource)) return;
      const matching = choices().filter(choice => props.initialDetailId && detailId(choice.resource) === props.initialDetailId);
      const preferred = matching.find(choice => choice.active && choice.resource.placement === 'PRIMARY') ?? matching[0]
        ?? (!props.initialDetailId ? choices()[0] : null);
      filters.resource = preferred?.resource.id ?? '';
    }

    async function catalogue(requestSignal) {
      const data = await get('infrastructure/history?' + new URLSearchParams({ kind: props.kind }), requestSignal);
      if (requestSignal.aborted) return;
      policy.value = data;
      catalogueAt = Date.now();
      if (!data.enabled) return;
      offset = Math.min(0, data.observedAt - Date.now());
      if (!filters.width) filters.width = String(data.settings.tiers[0].resolutionSeconds);
      pick();
    }

    async function load(requestSignal, mode) {
      try {
        if (mode === 'live' && Date.now() - catalogueAt > 10_000) await catalogue(requestSignal);
        if (!policy.value?.enabled || requestSignal.aborted) return;
        const settings = policy.value.settings;
        const width = Number(filters.width) * 1000;
        if (mode === 'live') {
          const now = Math.floor((Date.now() + offset) / 1000) * 1000;
          filters.from = asInput(Math.ceil(now / width) * width - Math.min(18, settings.maxQueryBuckets) * width);
          filters.to = asInput(now);
        }
        filters.error = '';
        if (!filters.resource) return;
        const start = Date.parse(filters.from + 'Z'), end = Date.parse(filters.to + 'Z');
        const from = Math.floor(start / width) * width, to = Math.ceil(end / width) * width;
        if (!Number.isFinite(from) || !Number.isFinite(to) || start >= end || end > Date.now() || (to - from) / width > settings.maxQueryBuckets) {
          filters.error = 'Choose a valid UTC range within the bucket limit.';
          return;
        }
        const params = new URLSearchParams({ kind: props.kind, id: filters.resource, fromMs: from, toMs: to, resolutionSeconds: filters.width });
        const data = await get('infrastructure/history?' + params, requestSignal);
        if (!requestSignal.aborted) result.value = data;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) filters.error = failure.status === 503
          ? 'Infrastructure history storage is unavailable.' : 'Could not load the infrastructure history.';
      }
    }

    whenMounted(async () => {
      try {
        await catalogue(signal);
        if (policy.value?.enabled && !signal.aborted) refresh.refresh();
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) filters.error = 'Could not load the history settings.';
      }
    });
    function input(name) {
      return ui('input', { type: 'datetime-local', step: 1, required: true, value: filters[name],
        onInput: event => { refresh.setMode('fixed'); filters[name] = event.target.value; } });
    }
    function selectFilter(key, value) {
      filters[key] = value;
      result.value = null;
      if (key === 'node') {
        filters.resource = '';
        pick();
      }
      if (refresh.mode.value !== 'fixed') refresh.refresh();
    }

    return () => {
      const data = policy.value;
      const displayed = result.value;
      const queue = props.kind === 'QUEUE';
      const nodes = new Map((data?.nodes ?? []).map(node => [node.nodeId, node.name]));
      for (const item of data?.resources ?? []) {
        const resource = item.resource;
        if (!nodes.has(resource.nodeId)) nodes.set(resource.nodeId, resource.nodeName + ' · previous runtime ' + resource.nodeId.slice(-6));
      }
      const options = choices().map(({ resource, active }) => [resource.id, [resource.name, resource.nodeName,
        placements[resource.placement], !active ? 'Previous runtime ' + resource.nodeId.slice(-6) : null].filter(Boolean).join(' · ')]);
      const nodeState = data?.nodes.find(node => node.nodeId === filters.node)?.state;
      return ui('section', { class: 'data-panel history-panel infrastructure-history', 'aria-labelledby': 'infrastructure-history-heading' }, [
        ui('div', { class: 'data-toolbar' }, [ui('h2', { id: 'infrastructure-history-heading' }, queue ? 'Queue history' : 'Cache history'),
          data?.enabled && timelineRefreshControl(refresh)]),
        errorMessage(filters.error),
        !data && !filters.error && ui('p', { class: 'data-empty' }, 'Loading history settings…'),
        data && !data.enabled && ui('p', { class: 'data-empty' }, (queue ? 'Queue' : 'Cache') + ' history is disabled in Management.'),
        data?.enabled && ui('form', { class: 'history-controls', onSubmit: event => { event.preventDefault(); refresh.refresh(); } }, [
          field('Start (UTC)', input('from')), field('End (UTC)', input('to')),
          field('Bucket size', select(filters.width, data.settings.tiers.map(tier => [String(tier.resolutionSeconds), widthLabel(tier.resolutionSeconds)]),
            value => selectFilter('width', value))),
          field('Reporting node', select(filters.node, [['', 'All reporting nodes'], ...nodes], value => selectFilter('node', value))),
          field(queue ? 'Queue' : 'Cache', select(filters.resource, [['', 'Select a resource'], ...options], value => selectFilter('resource', value))),
          ui('button', { type: 'submit', class: 'data-button', disabled: refresh.loading.value }, 'Apply range'),
        ]),
        data?.enabled && ui('p', { class: 'observation' }, queue
          ? 'QueueCache waiting records from a local store or ready primary. QueueWorker job states are available in its live details.'
          : 'Each series is one node placement. Stored records are node-local, and a primary outbox count includes blocked operations.'),
        data?.enabled && nodeState === 'disabled' && ui('p', { class: 'data-empty' }, 'Collection is disabled on the selected node.'),
        data?.enabled && nodeState === 'unobserved' && ui('p', { class: 'data-empty' }, 'No history source report from the selected node.'),
        data?.enabled && !filters.resource && ui('p', { class: 'data-empty' }, options.length ? 'Choose a resource to show its history.' : 'No retained resources for this selection.'),
        data?.enabled && ['partial', 'disk_error', 'budget_rejected', 'poll_error'].includes(displayed?.collectionState ?? data.collectionState)
          && ui('p', { class: 'data-notice data-warning' }, 'Collection is incomplete. The charts use committed measurements.'),
        displayed?.resource && ui('p', { class: 'observation' }, [displayed.resource.name, displayed.resource.nodeName,
          placements[displayed.resource.placement]].join(' · ')),
        displayed && !displayed.resource && ui('p', { class: 'data-empty' }, 'No retained history for this resource.'),
        displayed?.resource && [
          ui('p', { class: 'observation' }, 'Bars show sample-weighted averages. Amber bars have partial coverage.'),
          graph(displayed.buckets, queue ? 'QUEUE_WAITING' : 'CACHE_ENTRIES'),
          !queue && displayed.resource.placement === 'PRIMARY' && graph(displayed.buckets, 'CACHE_PENDING'),
        ],
      ]);
    };
  },
};

function detailOption({ resource, active }, currentSource) {
  const placement = resource.placement === 'PRIMARY' && currentSource !== resource.nodeId
    ? 'Historical primary' : placements[resource.placement];
  return [resource.nodeName, placement, resource.nodeId.slice(-8), active ? '' : 'Previous runtime']
    .filter(Boolean).join(' · ');
}

function detailSeries(snapshot, range, metric, label, color) {
  return { label, color, points: range ? timelinePoints(snapshot?.buckets, range, bucket => {
    const sample = bucket.metrics[metric];
    return sample && { value: sample.average, partial: sample.partial };
  }) : [] };
}

const InfrastructureDetailHistory = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const queryBase = new URLSearchParams({ kind: props.kind }).toString();
    const policy = cell(null);
    const results = cell(null);
    const currentSource = cell(null);
    const storeId = cell('');
    const callerId = cell('');
    const primaryId = cell('');
    const error = cell('');
    const queue = props.kind === 'QUEUE';
    const local = props.detailId.startsWith('LOCAL:');
    const matching = selectValue(() => (policy.value?.resources ?? []).filter(choice =>
      choice.resource.placement !== 'WORKER' && detailId(choice.resource) === props.detailId));
    const stores = selectValue(() => matching.value.filter(choice => choice.resource.placement !== 'CALLER'));
    const callers = selectValue(() => matching.value.filter(choice => choice.resource.placement === 'CALLER'));
    const primaries = selectValue(() => stores.value.filter(choice => choice.resource.placement === 'PRIMARY'));
    const defaultPrimary = selectValue(() => primaries.value.find(choice => choice.resource.nodeId === currentSource.value));
    const primary = selectValue(() => primaries.value.find(choice => choice.resource.id === primaryId.value) ?? defaultPrimary.value);
    const defaultStore = selectValue(() => local ? stores.value.find(choice => choice.resource.placement === 'LOCAL'
      && (!queue || choice.resource.nodeId === currentSource.value)) : defaultPrimary.value);
    const store = selectValue(() => stores.value.find(choice => choice.resource.id === storeId.value) ?? defaultStore.value);
    const defaultCaller = selectValue(() => callers.value.find(choice => choice.active &&
      choice.resource.nodeId === store.value?.resource.nodeId) ?? callers.value.find(choice => choice.active) ?? callers.value[0]);
    const caller = selectValue(() => callers.value.find(choice => choice.resource.id === callerId.value) ?? defaultCaller.value);
    let offset = 0;
    let catalogueAt = 0;
    const timeline = useDetailTimeline(signal, load, () => policy.value?.enabled
      ? Math.max(2000, policy.value.settings.pollIntervalMs) : 0, { clock: () => Date.now() + offset });

    async function catalogue(requestSignal) {
      const data = await get('infrastructure/history?' + queryBase, requestSignal);
      if (requestSignal.aborted) return;
      policy.value = data;
      catalogueAt = Date.now();
      offset = Math.min(0, data.observedAt - catalogueAt);
    }

    async function observeSource(requestSignal) {
      if (local && !queue) return null;
      const path = queue ? 'queues/detail' : 'caches/detail';
      try {
        const snapshot = await get(path + '?' + new URLSearchParams({ id: props.detailId }), requestSignal);
        if (queue) {
          const item = snapshot.queue;
          return item?.scope === 'node' || item?.depthSourceNodeId === item?.primaryNodeId
            ? item?.depthSourceNodeId ?? null : null;
        }
        return snapshot.cache?.primaryState === 'ready' ? snapshot.cache.primaryNodeId : null;
      } catch (failure) {
        if (requestSignal.aborted || failure.status === 401) throw failure;
        return null;
      }
    }

    async function load(requestSignal, range, mode) {
      try {
        if (mode === 'live') {
          const source = await observeSource(requestSignal);
          if (requestSignal.aborted) return false;
          currentSource.value = source;
          if ((source && !defaultStore.value) || Date.now() - catalogueAt > 10_000) await catalogue(requestSignal);
        }
        if (requestSignal.aborted || !policy.value?.enabled) return false;
        const window = historyWindow(policy.value.settings, range);
        if (!window) {
          error.value = 'This range exceeds the configured bucket limit.';
          return false;
        }
        const selections = [store.value, caller.value, !queue && primary.value];
        const ids = [...new Set(selections.filter(Boolean).map(({ resource }) => resource.id))];
        const responses = await Promise.all(ids.map(async id => [id, await get('infrastructure/history?' +
          new URLSearchParams({ kind: props.kind, id, ...window }), requestSignal)]));
        if (requestSignal.aborted) return false;
        results.value = { range, byId: new Map(responses) };
        error.value = '';
        return true;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) error.value = 'Could not load activity history.';
        return false;
      }
    }

    whenMounted(async () => {
      try {
        await catalogue(signal);
        if (!signal.aborted && policy.value?.enabled) timeline.refresh.refresh();
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) error.value = 'Could not load history settings.';
      }
    });

    const optionLabel = choice => detailOption(choice, currentSource.value);

    function picker(label, choices, current, fallback) {
      if (!choices.length || (choices.length === 1 && choices[0] === fallback && !current.value)) return null;
      return field(label, select(current.value, [['', 'Automatic · ' + (fallback ? optionLabel(fallback) : 'Current source unavailable')],
        ...choices.map(choice => [choice.resource.id, optionLabel(choice)])], value => {
        current.value = value;
        timeline.refresh.refresh();
      }));
    }

    return () => {
      const data = policy.value;
      const range = results.value?.range;
      const byId = results.value?.byId;
      const storeData = byId?.get(store.value?.resource.id);
      const callerData = byId?.get(caller.value?.resource.id);
      const primaryData = !queue && byId?.get(primary.value?.resource.id);
      const operationMetrics = queue ? ['QUEUE_ENQUEUE_PER_SECOND', 'QUEUE_DEQUEUE_PER_SECOND']
        : ['CACHE_READS_PER_SECOND', 'CACHE_WRITES_PER_SECOND'];
      const measures = [
        [queue ? 'QUEUE_WAITING' : 'CACHE_ENTRIES', storeData],
        ...operationMetrics.map(metric => [metric, callerData]),
        ['CACHE_PENDING', primaryData],
      ].filter(([, response]) => response?.resource && response.buckets.length);
      const depth = detailSeries(storeData, range, queue ? 'QUEUE_WAITING' : 'CACHE_ENTRIES', queue ? 'Waiting records' : 'Stored records', '#087966');
      const capacity = queue && props.capacity > 0 && depth.points.some(point => Number.isFinite(point.value))
        ? [{ label: 'Current capacity', color: '#955519', points: [range.fromMs, range.toMs].map(at => ({ at, value: props.capacity })) }]
        : [];
      return ui('section', { class: 'data-panel detail-timeline', 'aria-label': 'Activity timeline' }, [
        ui('h3', queue ? 'Queue timeline' : 'Cache timeline'),
        errorMessage(error.value),
        !data && !error.value && ui('p', { class: 'data-empty' }, 'Loading history settings…'),
        data && !data.enabled && ui('p', { class: 'data-empty' }, 'Activity history is disabled in Management.'),
        data?.enabled && [
          timelineControls(timeline, [
            picker(queue ? 'Depth source' : 'Storage location', stores.value, storeId, defaultStore.value),
            picker('Operation caller', callers.value, callerId, defaultCaller.value),
            !queue && !local && picker('Replication source', primaries.value, primaryId, defaultPrimary.value),
          ]),
          [data, storeData, callerData, primaryData].some(snapshot =>
            ['partial', 'disk_error', 'budget_rejected', 'poll_error'].includes(snapshot?.collectionState))
            && ui('p', { class: 'data-notice data-warning' }, 'Collection is incomplete. The charts use committed measurements.'),
          ui('div', { class: 'detail-timeline-graphs' }, [
            timelineGraph({ title: queue ? 'Queue depth' : 'Stored records', range, series: [depth, ...capacity],
              hint: store.value ? optionLabel(store.value) : 'No measurements from the current source' }),
            (caller.value || (queue ? data.settings.queueRatesEnabled : data.settings.cacheRatesEnabled)) && timelineGraph({
              title: queue ? 'Queue operations' : 'Cache operations', range,
              hint: caller.value && optionLabel(caller.value),
              format: value => Number.isFinite(value) ? number.format(value) + ' ' + metrics[operationMetrics[0]][1] : '—',
              series: [
                detailSeries(callerData, range, operationMetrics[0], queue ? 'Enqueued' : 'Reads', '#186390'),
                detailSeries(callerData, range, operationMetrics[1], queue ? 'Dequeued' : 'Writes', '#724399'),
              ],
            }),
            !queue && !local && timelineGraph({
              title: 'Pending replication', range,
              hint: primary.value ? optionLabel(primary.value) : 'No measurements from the current primary',
              series: [detailSeries(primaryData, range, 'CACHE_PENDING', 'Pending operations', '#955519')],
            }),
          ]),
          measures.length > 0 && ui('details', { class: 'history-details' }, [
            ui('summary', 'Bucket details'),
            ...measures.map(([metric, response]) => bucketTable(response.buckets, metric)),
          ]),
        ],
      ]);
    };
  },
};

export const InfrastructureHistoryView = {
  initialize(props, { emit }) {
    const onUnauthorized = () => emit('unauthorized');
    return () => props.detail ? ui(InfrastructureDetailHistory, {
      kind: props.kind, detailId: props.initialDetailId, capacity: props.capacity, onUnauthorized,
    }) : ui(InfrastructureHistoryInventory, {
      kind: props.kind, initialDetailId: props.initialDetailId, onUnauthorized,
    });
  },
};

function workerSeries(snapshot, range, metric, label, color) {
  return { label, color, points: range ? timelinePoints(snapshot.buckets, range, bucket => {
    const sample = bucket.worker;
    if (!sample || sample.observedSeconds <= 0 || metric === 'executionP95Ms' && !sample.executionLatencySamples) return null;
    return { value: sample[metric], partial: sample.partial };
  }) : [] };
}

const perSecond = value => Number.isFinite(value) ? number.format(value) + ' records/s' : '—';

function workerGraphs(response, range) {
  return [
    timelineGraph({ title: 'Worker load', range, series: [
      detailSeries(response, range, 'QUEUE_WORKER_WAITING', 'Waiting', '#186390'),
      detailSeries(response, range, 'QUEUE_WORKER_RUNNING', 'Running', '#087966'),
    ] }),
    timelineGraph({ title: 'Job outcomes', range, hint: 'Terminal jobs per bucket', series: [
      workerSeries(response, range, 'completed', 'Completed', '#087966'),
      workerSeries(response, range, 'failed', 'Failed', '#a24529'),
    ] }),
    timelineGraph({ title: 'p95 execution time', range, hint: 'Approximate p95 from terminal job durations',
      format: value => Number.isFinite(value) ? number.format(value) + ' ms' : '—',
      series: [workerSeries(response, range, 'executionP95Ms', 'Execution p95', '#724399')],
    }),
  ];
}

function producerGraphs(response, range) {
  return [
    timelineGraph({ title: 'Producer queue', range, series: [
      detailSeries(response, range, 'PRODUCER_QUEUE_DEPTH', 'Queued records', '#186390'),
      detailSeries(response, range, 'PRODUCER_QUEUE_CAPACITY', 'Capacity', '#955519'),
    ] }),
    timelineGraph({ title: 'Producer record rates', range, format: perSecond,
      hint: 'Submission counts the local handoff to EventBus.',
      series: [
        detailSeries(response, range, 'PRODUCER_SUBMITTED_PER_SECOND', 'Submitted', '#087966'),
        detailSeries(response, range, 'PRODUCER_DROPPED_PER_SECOND', 'Dropped', '#a24529'),
      ],
    }),
  ];
}

export const InfrastructureInstanceTimeline = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const policy = cell(null);
    const result = cell(null);
    const error = cell('');
    const selectedSource = cell('');
    const producer = props.kind === 'PRODUCER';
    const title = producer ? 'Producer' : 'Worker';
    const sourceScope = producer ? 'Producer pool' : 'Worker instance';
    const placement = producer ? 'PRODUCER' : 'WORKER';
    const enabledKey = producer ? 'producerHistoryEnabled' : 'queueWorkerHistoryEnabled';
    const candidates = selectValue(() => (policy.value?.resources ?? []).map(choice => choice.resource).filter(resource =>
      resource.placement === placement && resource.nodeId === props.nodeId && resource.instanceId &&
      (producer || (props.instanceId ? resource.instanceId === props.instanceId
        : props.workerId === 'WORKER:' + resource.nodeId + ':' + resource.instanceId))));
    const source = selectValue(() => candidates.value.find(item => item.id === selectedSource.value)
      ?? (candidates.value.length === 1 ? candidates.value[0] : null));
    const enabled = selectValue(() => policy.value?.enabled && policy.value.settings[enabledKey]);
    let offset = 0;
    let catalogueAt = 0;
    const timeline = useDetailTimeline(signal, load, () => enabled.value
      ? Math.max(2000, policy.value.settings.pollIntervalMs) : 0, { clock: () => Date.now() + offset });

    async function catalogue(requestSignal) {
      const data = await get('infrastructure/history?' + new URLSearchParams({ kind: props.kind }), requestSignal);
      if (requestSignal.aborted) return;
      const previousId = source.value?.id;
      policy.value = data;
      if (!candidates.value.some(item => item.id === selectedSource.value)) selectedSource.value = '';
      if (source.value?.id !== previousId) {
        result.value = null;
        error.value = '';
      }
      catalogueAt = Date.now();
      if (Number.isFinite(data.observedAt)) offset = Math.min(0, data.observedAt - catalogueAt);
    }

    async function load(requestSignal, range, mode) {
      try {
        if (!policy.value || (mode === 'live' || !source.value) && Date.now() - catalogueAt > 10_000) await catalogue(requestSignal);
        const sourceId = source.value?.id;
        if (requestSignal.aborted || !enabled.value || !sourceId) return false;
        const window = historyWindow(policy.value.settings, range);
        if (!window) {
          error.value = 'This range exceeds the configured bucket limit.';
          return false;
        }
        const query = new URLSearchParams({ kind: props.kind, id: sourceId, ...window });
        const response = await get('infrastructure/history?' + query, requestSignal);
        if (requestSignal.aborted || source.value?.id !== sourceId) return false;
        result.value = { sourceId, response, range };
        error.value = '';
        return true;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) {
          if (producer && !policy.value && (failure.status === 400 || failure.status === 404)) policy.value = { enabled: false };
          else error.value = 'Could not load ' + title.toLowerCase() + ' history.';
        }
        return false;
      }
    }

    whenMounted(timeline.refresh.refresh);

    function chooseSource(id) {
      selectedSource.value = id;
      result.value = null;
      error.value = '';
      timeline.refresh.refresh();
    }

    return () => {
      const { response, range } = result.value?.sourceId === source.value?.id ? result.value ?? {} : {};
      const scopeOptions = candidates.value.map(item => [item.id, item.instanceId]);
      return ui('section', { class: 'data-panel detail-timeline', 'aria-label': 'Activity timeline' }, [
        ui('h3', title + ' timeline'),
        errorMessage(error.value),
        !policy.value && !error.value && ui('p', { class: 'data-empty' }, 'Loading history settings…'),
        policy.value && !enabled.value && ui('p', { class: 'data-empty' }, title + ' history is disabled in Management.'),
        enabled.value && [
          timelineControls(timeline, [scopeOptions.length > 1 && field(sourceScope,
            select(source.value?.id ?? '', [['', 'Select a source'], ...scopeOptions], chooseSource))]),
          !source.value && ui('p', { class: 'data-empty' }, scopeOptions.length
            ? 'Select a source to view retained history.'
            : 'No retained history for this ' + (producer ? 'producer pool' : 'worker instance') + '.'),
          [policy.value, response].some(item => ['partial', 'disk_error', 'budget_rejected', 'poll_error'].includes(item?.collectionState))
            && ui('p', { class: 'data-notice data-warning' }, 'Collection is incomplete. The charts use committed measurements.'),
          source.value && ui('p', { class: 'observation' }, [source.value.nodeName, sourceScope + ' ' + source.value.instanceId].join(' · ')),
          response?.buckets.some(bucket => bucket.worker?.executionP95Overflow)
            && ui('p', { class: 'observation' }, 'p95 values above the histogram bounds are shown at the upper limit.'),
          ui('div', { class: 'detail-timeline-graphs' }, producer ? producerGraphs(response, range) : workerGraphs(response, range)),
        ],
      ]);
    };
  },
};
