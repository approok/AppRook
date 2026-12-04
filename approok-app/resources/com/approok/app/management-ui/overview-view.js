import { cell, mutable, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { TopologyAtlas } from './cluster-node-views.js';
import { action, actionBar, actionLink, count, errorMessage, measurement, observation, timelineRefreshControl,
  useManagementData, useTimelineRefresh } from './management-view.js';
import { bucketRows, reporterIds } from './traffic-history-view.js';

const sources = {
  topology: 'cluster/topology', health: 'nodes/health', caches: 'caches/list', consumers: 'consumers/list',
  http: 'http-servers/list', queues: 'queues/list', tcp: 'tcp-servers/list', traffic: 'traffic/snapshot',
};
const protocols = {
  HTTP: { label: 'HTTP', unit: ' req/s', bytes: 1 },
  EVENTBUS: { label: 'EventBus', unit: ' msg/s', bytes: 1 },
  TCP: { label: 'TCP', unit: ' KiB/s', bytes: 1024 },
};
const refreshInterval = 20_000;
const clock = new Intl.DateTimeFormat(undefined, { hour: 'numeric', minute: '2-digit' });

function total(rows, key, partial = false) {
  if (!rows) return null;
  const values = rows.map(row => row[key]).filter(Number.isFinite);
  if (!values.length && (rows.length || partial)) return null;
  return values.reduce((sum, value) => sum + value, 0);
}

function coverage(record, partial) {
  if (record.error) return record.data ? 'Previous observation' : 'Unavailable';
  return partial ? 'Partial observation' : '';
}

function metric(title, address, value, unit, detail, status) {
  return ui('a', { class: 'data-panel overview-metric', href: address }, [
    ui('span', { class: 'overview-metric-title' }, [title, ui('span', { 'aria-hidden': 'true' }, '↗')]),
    ui('strong', [measurement(value, ''), Number.isFinite(value) && ui('small', unit)]),
    ui('span', { class: 'observation' }, detail),
    status && ui('span', { class: 'overview-coverage' }, status),
  ]);
}

function summaryField(label, link, value, status) {
  return ui('div', [
    ui('dt', ui('a', { href: link }, label)),
    ui('dd', [value, status && ui('span', { class: 'overview-coverage' }, status)]),
  ]);
}

function operationSummary(records) {
  const { http, tcp, queues, health, topology, caches, consumers } = records;
  const gateways = http.data?.servers.filter(server => server.kind === 'gateway' && server.state === 'listening');
  const listeners = tcp.data?.servers.filter(server => server.kind === 'application' && server.state === 'listening');
  const workers = queues.data?.queues.filter(queue => queue.kind === 'QueueWorker');
  const waiting = total(workers, 'waiting', queues.data?.partial);
  const running = total(workers, 'running', queues.data?.partial);
  const healthy = health.data?.nodes.filter(node => node.status === 'healthy').length;
  const members = health.data?.nodes.length;
  const currentMembers = topology.data?.nodes.length;

  return ui('section', { class: 'overview-section', 'aria-labelledby': 'overview-operations' }, [
    ui('h2', { id: 'overview-operations' }, 'Operating metrics'),
    ui('div', { class: 'overview-metrics' }, [
      metric('Gateway requests', '#http-servers', total(gateways, 'requestsPerSecond', http.data?.partial),
        'req/s', 'Last 60 seconds', coverage(http, http.data?.partial)),
      metric('Jobs waiting', '#queues', waiting, 'jobs',
        Number.isFinite(running) ? count(running) + ' running · QueueWorkers' : 'QueueWorkers',
        coverage(queues, queues.data?.partial || workers?.some(worker => !Number.isFinite(worker.waiting) || !Number.isFinite(worker.running)))),
      metric('TCP connections', '#tcp-servers', total(listeners, 'activeConnections', tcp.data?.partial),
        'open', 'Application listeners', coverage(tcp, tcp.data?.partial)),
    ]),
    ui('dl', { class: 'overview-inventory' }, [
      summaryField('Healthy nodes', '#nodes', Number.isFinite(healthy) ? count(healthy) + ' / ' + count(members) : '—',
        coverage(health, health.data?.partial || (Number.isFinite(currentMembers) && members !== currentMembers))),
      summaryField('Observed caches', '#caches', count(caches.data?.caches.length), coverage(caches, caches.data?.partial)),
      summaryField('Consumer topics', '#consumers', count(consumers.data?.consumers.length), coverage(consumers, consumers.data?.partial)),
    ]),
  ]);
}

function trendPlot(points, protocol) {
  const graphWidth = 560;
  const graphHeight = 118;
  const available = points.filter(point => Number.isFinite(point.rate));
  const ceiling = Math.max(0.01, ...available.map(point => point.rate));
  const x = index => 5 + (graphWidth - 10) * (index + .5) / points.length;
  const y = value => graphHeight - 5 - (graphHeight - 10) * value / ceiling;
  let path = '';
  let previous = null;
  const dots = [];
  points.forEach((point, index) => {
    if (!Number.isFinite(point.rate)) {
      previous = null;
      return;
    }
    const px = x(index);
    const py = y(point.rate);
    path += (previous ? ' L ' : ' M ') + px + ' ' + py;
    previous = point;
    dots.push(ui('circle', { key: point.startMs, cx: px, cy: py, r: 3, 'data-coverage': point.status }, [
      ui('title', clock.format(point.startMs) + ' · ' + measurement(point.rate, protocol.unit) +
        (point.status === 'partial' ? ' · Partial' : '')),
    ]));
  });
  return ui('figure', { class: 'overview-trend' }, [
    ui('div', { class: 'overview-plot' }, [
      ui('div', { class: 'overview-axis', 'aria-hidden': 'true' }, [ui('span', measurement(ceiling, '')), ui('span', '0')]),
      ui('svg', {
        class: 'overview-series', viewBox: '0 0 ' + graphWidth + ' ' + graphHeight, preserveAspectRatio: 'none',
        role: 'img', 'aria-label': protocol.label + ' history. Rate in' + protocol.unit + '. Gaps indicate missing observations.',
      }, [
        ui('path', { class: 'overview-grid', d: 'M0 5H560 M0 59H560 M0 113H560' }),
        ui('path', { class: 'overview-line', d: path }),
        ...dots,
      ]),
    ]),
    ui('figcaption', { class: 'overview-time-axis observation' }, [
      ui('span', clock.format(points[0].startMs)), ui('span', clock.format(points.at(-1).endMs)),
    ]),
  ]);
}

function trafficSection(selected, setProtocol, record, trend, refresh) {
  const info = protocols[selected];
  const snapshot = record.data;
  const names = new Map(snapshot?.nodes.map(node => [node.nodeId, node.name || node.nodeId]));
  const links = (snapshot?.links ?? []).filter(link => link.protocol === selected &&
    Number.isFinite(link.ratePerMinute) && link.ratePerMinute > 0).sort((a, b) => b.ratePerMinute - a.ratePerMinute);
  const current = snapshot && (links.length || !snapshot.partial)
    ? links.reduce((sum, link) => sum + link.ratePerMinute / (60 * info.bytes), 0) : null;
  const points = trend.points;
  const available = points.some(point => Number.isFinite(point.rate));
  const incomplete = available && points.some(point => point.status !== 'reported');

  return ui('section', {
    class: 'overview-section overview-traffic', 'data-protocol': selected, 'aria-labelledby': 'overview-traffic',
  }, [
    ui('div', { class: 'data-toolbar' }, [
      ui('h2', { id: 'overview-traffic' }, 'Traffic focus'),
      ui('div', { class: 'traffic-filters', role: 'group', 'aria-label': 'Overview traffic protocol' },
        Object.entries(protocols).map(([id, item]) => ui('button', {
          key: id, type: 'button', class: 'data-button', 'data-protocol': id,
          'aria-pressed': id === selected, onClick: () => setProtocol(id),
        }, [ui('span', { class: 'traffic-swatch', 'aria-hidden': 'true' }), item.label]))),
      !trend.disabled && timelineRefreshControl(refresh),
    ]),
    ui('div', { class: 'overview-traffic-grid' }, [
      ui('div', { class: 'data-panel overview-traffic-panel' }, [
        ui('div', { class: 'overview-traffic-heading' }, [
          ui('div', [
            ui('h3', info.label + ' history'),
            ui('p', { class: 'observation' }, [Number.isFinite(snapshot?.windowSeconds)
              ? 'Current rate · ' + measurement(snapshot.windowSeconds / 60, ' min average') : 'Current rate',
              coverage(record, snapshot?.partial) ? ' · ' + coverage(record, snapshot?.partial) : '']),
          ]),
          ui('strong', { class: 'overview-traffic-value' }, measurement(current, info.unit)),
        ]),
        errorMessage(trend.error),
        available ? trendPlot(points, info) : ui('p', { class: 'data-empty overview-trend-empty', role: 'status' },
          trend.disabled ? 'Traffic history is disabled.' : refresh.loading.value ? 'Loading traffic history…' : trend.error
            ? 'Traffic history is unavailable.' : 'Waiting for completed traffic buckets.'),
        incomplete && ui('p', { class: 'observation' }, 'Outlined points are partial observations. Gaps indicate missing data.'),
      ]),
      ui('div', { class: 'data-panel overview-traffic-panel' }, [
        ui('div', { class: 'overview-traffic-heading' }, [
          ui('h3', 'Busiest routes'),
          ui('a', { href: '#traffic' }, 'Open Traffic'),
        ]),
        links.length ? ui('ol', { class: 'overview-routes' }, links.slice(0, 3).map(link =>
          ui('li', { key: JSON.stringify([link.fromNodeId, link.toNodeId]) }, [
            ui('span', (names.get(link.fromNodeId) ?? link.fromNodeId) + ' → ' +
              (names.get(link.toNodeId) ?? link.toNodeId)),
            ui('strong', measurement(link.ratePerMinute / (60 * info.bytes), info.unit)),
          ]))) : ui('p', { class: 'data-empty' }, !snapshot || snapshot.partial
          ? 'No routes reported for this protocol.' : 'No traffic observed for this protocol.'),
        snapshot?.partial && ui('p', { class: 'observation overview-coverage' }, 'Traffic coverage is partial.'),
      ]),
    ]),
  ]);
}

export const OverviewView = {
  initialize(_, { emit }) {
    const { get, signal } = useManagementData(emit);
    const records = mutable(Object.fromEntries(Object.keys(sources).map(key => [key, { data: null, error: false }])));
    const protocol = cell('HTTP');
    const loading = cell(false);
    const trend = mutable({ points: [], error: '', disabled: false });
    const lastCheck = selectValue(() => records.topology.data?.observedAt);
    const trendRefresh = useTimelineRefresh(signal, loadTrend, () => trend.disabled ? 0 : refreshInterval);
    let capabilities;
    let capabilitiesRequest;
    let lastRange;
    let poll;

    async function load(key, path) {
      try {
        const data = await get(path);
        if (!signal.aborted) records[key] = { data, error: false };
      } catch (error) {
        if (!signal.aborted && error.status !== 401) records[key] = { ...records[key], error: true };
      }
    }

    function readCapabilities() {
      if (capabilities) return capabilities;
      capabilitiesRequest ??= get('traffic/history-capabilities').then(result => { capabilities = { ...result, receivedAt: performance.now() }; return capabilities; })
        .finally(() => { capabilitiesRequest = null; });
      return capabilitiesRequest;
    }

    async function loadTrend(requestSignal, mode) {
      const selected = protocol.value;
      trend.error = '';
      try {
        const options = await readCapabilities();
        if (requestSignal.aborted) return;
        const policy = options.trends;
        const tier = policy?.tiers[0];
        trend.disabled = !tier;
        if (!tier) return;
        let range = lastRange;
        if (mode === 'live') {
          const step = tier.resolutionSeconds * 1000;
          const end = Math.floor((options.observedAt + Math.max(0, performance.now() - options.receivedAt)) / step) * step;
          const limit = Math.min(12, policy.maxQueryBuckets, Math.floor(tier.retentionSeconds / tier.resolutionSeconds));
          range = { fromMs: end - step * limit, toMs: end, resolutionSeconds: tier.resolutionSeconds };
        }
        if (!range) return;
        const query = new URLSearchParams({ ...range, metric: selected });
        const { history } = await get('traffic/trends?' + query, requestSignal);
        if (requestSignal.aborted) return;
        lastRange = range;
        const ids = (records.topology.data?.nodes ?? options.nodes).map(node => node.nodeId);
        const reporters = reporterIds(history.buckets, ids, '');
        trend.points = bucketRows(history.buckets, reporters).map(point => ({
          ...point, rate: point.amount == null ? null : point.amount / (tier.resolutionSeconds * protocols[selected].bytes),
        }));
      } catch (error) {
        if (!requestSignal.aborted && error.status !== 401) trend.error = trend.points.length
          ? 'Could not refresh history. Showing the previous observation.' : 'Could not load traffic history.';
      }
    }

    async function refresh() {
      if (loading.value || signal.aborted) return;
      clearTimeout(poll);
      loading.value = true;
      try {
        await Promise.all(Object.entries(sources).map(([key, path]) => load(key, path)));
      } finally {
        if (!signal.aborted) {
          loading.value = false;
          if (!document.hidden) poll = setTimeout(refresh, refreshInterval);
        }
      }
    }

    function onVisibility() {
      if (document.hidden) clearTimeout(poll);
      else refresh();
    }
    onChangeOf(protocol, () => { trend.points = []; trendRefresh.refresh(); });
    whenMounted(() => {
      document.addEventListener('visibilitychange', onVisibility);
      refresh();
      trendRefresh.refresh();
    });
    whenRemoved(() => {
      clearTimeout(poll);
      document.removeEventListener('visibilitychange', onVisibility);
    });

    return () => ui('div', { class: 'data-page overview-page' }, [
      ui('section', { class: 'overview-section overview-topology', 'aria-label': 'Cluster topology' }, [
        actionBar(observation(lastCheck.value, 'Last observed'), [
          actionLink('#clusters', 'Open Clusters'),
          action('Refresh overview', 'Refreshing…', loading.value, () => { refresh(); trendRefresh.refresh(); }, true),
        ]),
        errorMessage(records.topology.error ? (records.topology.data ? 'Could not refresh topology. Showing the previous observation.'
          : 'Could not load cluster topology.') : ''),
        records.topology.data ? ui(TopologyAtlas, { topology: records.topology.data }) : loading.value &&
          ui('p', { class: 'data-empty', role: 'status' }, 'Loading topology…'),
      ]),
      operationSummary(records),
      trafficSection(protocol.value, value => { protocol.value = value; }, records.traffic, trend, trendRefresh),
    ]);
  },
};
