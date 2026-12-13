import { afterUpdate, cell, mutable, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { TopologyAtlas } from './cluster-node-views.js';
import { action, actionBar, actionLink, count, errorMessage, measurement, observation, timelineRefreshControl,
  useManagementData, useTimelineRefresh } from './management-view.js';
import { bucketRows, reporterIds } from './traffic-history-view.js';
import { mergeTrafficHistory, recordMetricSample, sampleDetails, samplePlot, summarizeGatewayRequests,
  summarizeInventoryCount, summarizeQueueWork, summarizeTcpConnections, summarizeTraffic,
  trafficHistoryQueryLimit } from './management-metrics.js';
import { joinNodeObservations, NodeComparison, selectAttentionNodes } from './node-presentation.js';

const sources = {
  topology: 'cluster/topology', health: 'nodes/health', caches: 'caches/list', consumers: 'consumers/list',
  http: 'http-servers/list', queues: 'queues/list', tcp: 'tcp-servers/list', traffic: 'traffic/snapshot',
};
const protocols = {
  HTTP: { label: 'HTTP', unit: ' req/s', amount: ' requests' },
  EVENTBUS: { label: 'EventBus', unit: ' msg/s', amount: ' messages' },
  TCP: { label: 'TCP', unit: ' KiB/s', amount: ' KiB' },
};
const refreshInterval = 20_000;
const metrics = {
  http: { summarize: summarizeGatewayRequests, value: 'requestsPerSecond' },
  queues: { summarize: summarizeQueueWork, value: 'waiting' },
  tcp: { summarize: summarizeTcpConnections, value: 'activeConnections' },
};

function coverage(record, partial) {
  if (record.error) return record.data ? 'Previous observation' : 'Unavailable';
  return partial ? 'Partial' : '';
}

function metric(record, title, address, unit, detail) {
  const { samples = [], summary = {} } = record;
  const status = coverage(record, summary.partial);
  return ui('article', { class: 'overview-metric' }, [
    ui('a', { class: 'overview-metric-title', href: address }, [
      ui('span', title), ui('span', { 'aria-hidden': 'true' }, '↗'),
    ]),
    ui('div', { class: 'metric-reading' }, [
      ui('strong', [measurement(record.value, ''), Number.isFinite(record.value) && ui('small', unit)]),
      samples.length > 1 && samplePlot(samples, { label: title, unit, compact: true }),
    ]),
    ui('span', { class: 'observation' }, detail(summary)),
    status && ui('span', { class: 'overview-coverage' }, status),
    samples.length === 1 && !status && ui('span', { class: 'observation' }, 'Waiting for next sample'),
    samples.at(-1)?.timeSource === 'received' && ui('span', { class: 'observation' }, 'Receipt time'),
    sampleDetails(title, samples, unit),
  ]);
}

function summaryField(label, link, value, status) {
  return ui('div', [
    ui('dt', ui('a', { href: link }, label)),
    ui('dd', [value, status && ui('span', { class: 'overview-coverage' }, status)]),
  ]);
}

function operationSummary(records, report) {
  const { http, tcp, queues, health, topology } = records;
  const inventory = (key, title) => {
    const record = records[key];
    const summary = summarizeInventoryCount(record.data?.[key], record.data?.partial);
    return summaryField(title, '#' + key, count(summary.count), coverage(record, summary.partial));
  };
  return ui('section', { class: 'overview-strip data-panel', 'aria-label': 'Operating metrics' }, [
    ui('div', { class: 'overview-metrics' }, [
      metric(http, 'Gateway requests', '#http-servers', ' req/s', data => data.rateWindowSeconds
        ? count(data.requestsInWindow) + ' in the last ' + data.rateWindowSeconds + ' s' : 'Listening gateways'),
      metric(queues, 'Jobs waiting', '#queues', ' jobs', data => count(data.running) + ' running'),
      metric(tcp, 'TCP connections', '#tcp-servers', ' open', () => 'Application listeners'),
    ]),
    ui('dl', { class: 'overview-inventory' }, [
      summaryField('Healthy nodes', '#nodes', report.healthyCount == null ? '—'
        : count(report.healthyCount) + ' / ' + count(report.totalCount),
      coverage(health.error ? health : topology, report.partial)),
      inventory('caches', 'Observed caches'), inventory('consumers', 'Consumer topics'),
    ]),
  ]);
}

function nodeSummary(report, ready, restore) {
  const rows = selectAttentionNodes(report.rows);
  const groups = rows.length ? [{ label: '', rows }] : [];
  const atlas = restore?.atlas && report.rows.some(row => row.nodeId === restore.nodeId);
  return ui('section', { class: 'overview-section', 'aria-label': 'Node health' }, [
    ui('div', { class: 'comparison-heading' }, [
      ui('h2', 'Nodes · Attention first'), actionLink('#nodes', 'Open Nodes'),
    ]),
    observation(report.healthObservedAt, 'Health checked'),
    !rows.length && ui('p', { class: 'data-empty' }, ready ? 'No nodes observed.' : 'Loading nodes…'),
    ui(NodeComparison, { model: { groups, rows: report.rows, ready, restore: atlas ? null : restore } }),
  ]);
}

function trendPlot(history, protocol, bars) {
  const points = history.map(point => ({
    ...point, timeMs: point.startMs, value: bars ? point.total : point.rate,
  }));
  const unit = bars ? protocol.amount : protocol.unit;
  const label = protocol.label + (bars ? ' interval totals' : ' rate');
  const ceiling = Math.max(...points.map(point => point.value ?? 0)) || 1;
  return ui('figure', { class: 'overview-trend' }, [
    ui('div', { class: 'overview-plot' }, [
      ui('div', { class: 'overview-axis', 'aria-hidden': 'true' }, [ui('span', measurement(ceiling, '')), ui('span', '0')]),
      samplePlot(points, { label, unit, ceiling, bars }),
    ]),
    ui('figcaption', { class: 'overview-time-axis observation' }, [
      ui('span', [unit.trim(), ' · ', points[0].resolutionSeconds, ' s intervals']),
      sampleDetails(label, points, unit),
    ]),
  ]);
}

function windowLabel(traffic) {
  switch (traffic.windowStatus) {
    case 'shared': return traffic.windowSeconds + ' s average';
    case 'mixed': return 'Mixed windows';
    case 'mixed-sampling': return 'Different sampling intervals';
    default: return 'Window unavailable';
  }
}

function trafficSection(selected, setProtocol, record, trend, refresh, totals) {
  const info = protocols[selected];
  const snapshot = record.data;
  const names = new Map(snapshot?.nodes?.map(node => [node.nodeId, node.name || node.nodeId]));
  const traffic = summarizeTraffic(snapshot, selected);
  const links = traffic.routes;
  const points = trend.points;
  const available = points.some(point => Number.isFinite(point.rate));
  const incomplete = points.some(point => point.partial);
  const provisional = points.some(point => point.provisional);
  const equalBins = points.every((p, i) => p.endMs - p.startMs === p.resolutionSeconds * 1000 &&
    (!i || p.startMs >= points[i - 1].endMs));
  const bars = totals.value && equalBins;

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
            ui('p', { class: 'observation' }, [windowLabel(traffic),
              coverage(record, traffic.partial) && ' · ' + coverage(record, traffic.partial)]),
          ]),
          ui('strong', { class: 'overview-traffic-value' }, measurement(traffic.totalRate, info.unit)),
        ]),
        available && ui('div', { class: 'history-display', role: 'group', 'aria-label': 'History display' },
          ['Rate', 'Interval totals'].map((label, index) => ui('button', {
            type: 'button', class: 'data-button', 'aria-pressed': !!index === bars, disabled: !!index && !equalBins,
            onClick: () => { totals.value = !!index; },
          }, label))),
        errorMessage(trend.error),
        available ? trendPlot(points, info, bars) : ui('p', { class: 'data-empty overview-trend-empty', role: 'status' },
          trend.disabled ? 'Traffic history is disabled.' : refresh.loading.value ? 'Loading traffic history…' : trend.error
            ? 'Traffic history is unavailable.' : 'Waiting for completed traffic buckets.'),
        incomplete && ui('p', { class: 'overview-coverage' }, 'Partial intervals are outlined. Gaps indicate missing reports.'),
        provisional && ui('p', { class: 'observation' }, 'Provisional intervals may change.'),
        trend.impactTrackingLimited && ui('p', { class: 'overview-coverage' }, 'Impact tracking is limited. Some impacts may be missing.'),
      ]),
      ui('div', { class: 'data-panel overview-traffic-panel' }, [
        ui('div', { class: 'overview-traffic-heading' }, [
          ui('h3', 'Busiest routes'),
          ui('a', { href: '#traffic' }, 'Open Traffic'),
        ]),
        links.length ? ui('ol', { class: 'overview-routes' }, links.map(link =>
          ui('li', { key: JSON.stringify([link.fromNodeId, link.toNodeId]) }, [
            ui('span', (names.get(link.fromNodeId) ?? link.fromNodeId) + ' → ' +
              (names.get(link.toNodeId) ?? link.toNodeId)),
            ui('strong', measurement(link.rate, info.unit)),
            ui('small', { class: 'observation' }, link.windowSeconds > 0 ? link.windowSeconds + ' s average' : 'Window unavailable'),
          ]))) : ui('p', { class: 'data-empty' }, !snapshot || snapshot.partial
          ? 'No routes reported for this protocol.' : 'No traffic observed for this protocol.'),
        snapshot?.partial && ui('p', { class: 'observation overview-coverage' }, 'Traffic coverage is partial.'),
      ]),
    ]),
  ]);
}

export const OverviewView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const records = mutable(Object.fromEntries(Object.keys(sources).map(key => [key, { data: null, error: false }])));
    const protocol = cell('HTTP');
    const totals = cell(false);
    const atlas = cell(null);
    const loading = cell(false);
    const trend = mutable({ points: [], error: '', disabled: false });
    const lastCheck = selectValue(() => records.topology.data?.observedAt);
    const trendRefresh = useTimelineRefresh(signal, loadTrend, () => trend.disabled ? 0 : refreshInterval);
    let capabilities;
    let capabilitiesRequest;
    let lastRange;
    let poll;

    if (props.restore?.atlas) {
      const step = props.restore;
      onChangeOf(() => Boolean(records.topology.data && (records.health.data || records.health.error)), ready => {
        if (!ready || signal.aborted) return;
        const button = [...atlas.value.querySelectorAll('[data-atlas-node]')].find(el => el.dataset.atlasNode === step.nodeId);
        if (!button) return;
        button.click();
        afterUpdate(() => {
          if (signal.aborted) return;
          window.scrollTo(0, step.scroll);
          atlas.value.querySelector('.atlas-details-link')?.focus({ preventScroll: true });
        });
      }, { flush: 'post' });
    }

    async function load(key, path) {
      try {
        const data = await get(path);
        if (signal.aborted) return;
        const metric = metrics[key];
        if (metric) {
          const summary = metric.summarize(data);
          const value = summary[metric.value];
          const { samples: previous = [], gap } = records[key];
          const samples = recordMetricSample(previous,
            { value, observedAt: data.observedAt, partial: summary.partial, gap }, Date.now());
          records[key] = { data, summary, value, samples, error: false, gap: gap && samples === previous };
        } else {
          records[key] = { data, error: false };
        }
      } catch (error) {
        if (!signal.aborted && error.status !== 401) records[key] = { ...records[key], error: true, gap: true };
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
        const tier = policy?.tiers?.[0];
        trend.disabled = !tier;
        if (!tier) return;
        let range = lastRange;
        if (mode === 'live') {
          const step = tier.resolutionSeconds * 1000;
          const end = Math.floor((options.observedAt + Math.max(0, performance.now() - options.receivedAt)) / step) * step;
          const limit = trafficHistoryQueryLimit({ ...tier, maxQueryBuckets: policy.maxQueryBuckets });
          if (!limit) { trend.disabled = true; return; }
          range = { fromMs: end - step * limit, toMs: end, resolutionSeconds: tier.resolutionSeconds };
        }
        if (!range) return;
        const query = new URLSearchParams({ ...range, metric: selected });
        const { history } = await get('traffic/trends?' + query, requestSignal);
        if (requestSignal.aborted) return;
        lastRange = range;
        const ids = (records.topology.data?.nodes ?? options.nodes).map(node => node.nodeId);
        const reporters = reporterIds(history.buckets, ids, '');
        const impacts = history.impacts ?? [];
        const rows = bucketRows(history.buckets, reporters, '', impacts).map(point => ({
          ...point, total: point.amount, partial: point.status === 'partial',
        }));
        const merged = mergeTrafficHistory(trend.points, {
          protocol: selected, resolutionSeconds: range.resolutionSeconds, rows, impacts,
          impactTrackingLimited: history.impactTrackingLimited,
        });
        trend.points = merged.points.filter(point => point.startMs >= range.fromMs && point.endMs <= range.toMs);
        trend.impactTrackingLimited = merged.impactTrackingLimited;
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
    onChangeOf(protocol, () => { trend.points = []; trend.impactTrackingLimited = false; trendRefresh.refresh(); });
    whenMounted(() => {
      document.addEventListener('visibilitychange', onVisibility);
      refresh();
      trendRefresh.refresh();
    });
    whenRemoved(() => {
      clearTimeout(poll);
      document.removeEventListener('visibilitychange', onVisibility);
    });

    return () => {
      const { topology, health } = records;
      const report = joinNodeObservations(topology.data && { ...topology.data, previous: topology.error },
        health.data && { ...health.data, previous: health.error });
      const ready = [health, topology].every(record => record.data || record.error);
      return ui('div', { class: 'data-page overview-page' }, [
        actionBar(observation(lastCheck.value, 'Last observed'), [
          action('Refresh overview', 'Refreshing…', loading.value, () => { refresh(); trendRefresh.refresh(); }, true),
        ]),
        operationSummary(records, report),
        nodeSummary(report, ready, props.restore),
        ui('section', { bind: atlas, class: 'overview-section overview-topology', 'aria-label': 'Cluster topology' }, [
          ui('div', { class: 'comparison-heading' }, [
            ui('h2', 'Cluster topology'), actionLink('#clusters', 'Open Clusters'),
          ]),
          errorMessage(topology.error ? (topology.data ? 'Could not refresh topology. Showing the previous observation.'
            : 'Could not load cluster topology.') : ''),
          topology.data ? ui(TopologyAtlas, { topology: topology.data }) : loading.value &&
            ui('p', { class: 'data-empty', role: 'status' }, 'Loading topology…'),
        ]),
        trafficSection(protocol.value, value => { protocol.value = value; }, records.traffic, trend, trendRefresh, totals),
      ]);
    };
  },
};
