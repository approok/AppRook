import { cell, mutable, ui, whenMounted } from './management-dom.js';
import { actionBar, count, errorMessage, observation, tablePanel, timelineRefreshControl,
  useManagementData, useTimelineRefresh } from './management-view.js';
import { HistoryChart } from './traffic-history-view.js';

const number = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 });
const utc = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric',
  hour: '2-digit', minute: '2-digit', second: '2-digit' });
const percent = value => number.format(value) + '%';
const milliseconds = value => number.format(value) + ' ms';
const localInput = value => new Date(value).toISOString().slice(0, 19);
const instant = value => Number.isFinite(value) ? ui('time', { datetime: new Date(value).toISOString() }, utc.format(value) + ' UTC') : '—';
const duration = seconds => seconds % 3600 === 0 ? seconds / 3600 + ' h'
  : seconds % 60 === 0 ? seconds / 60 + ' min' : seconds + ' s';

function field(label, control) { return ui('label', { class: 'history-field' }, [ui('span', label), control]); }
function select(value, options, change) {
  return ui('select', { value, onChange: event => change(event.target.value) },
    options.map(([id, label]) => ui('option', { key: id, value: id }, label)));
}
function graph(buckets, metric, fieldName, heading, format) {
  const points = buckets.map(bucket => ({ amount: bucket[fieldName],
    status: bucket[fieldName] == null ? 'missing' : bucket.coverage === 'partial' ? 'partial' : 'reported' }));
  return ui('div', { class: 'performance-plot' }, [
    ui('h3', heading),
    points.some(point => point.amount != null) ? ui(HistoryChart, { points, metric, label: heading + ' per UTC bucket', format })
      : ui('p', { class: 'data-empty' }, 'No samples in this range.'),
  ]);
}

function observations(points) {
  return tablePanel('Performance by bucket', ui('table', { class: 'resource-table performance-table' }, [
    ui('thead', ui('tr', ['Start (UTC)', 'Coverage', 'Observations', 'Errors', 'Error rate', 'Latency samples', 'Approx. p95', 'Last observation'].map(
      heading => ui('th', { scope: 'col' }, heading)))),
    ui('tbody', points.slice().reverse().map(point => {
      const observed = point.coverage !== 'missing';
      const status = !observed ? 'Missing' : point.coverage === 'partial' ? 'Partial' : point.observations === 0 ? 'Empty' : 'Observed';
      return ui('tr', { key: point.fromMs, 'data-coverage': status.toLowerCase() }, [
        ui('th', { scope: 'row' }, instant(point.fromMs)), ui('td', status + (point.finalized ? '' : ' · Open')),
        ui('td', observed ? count(point.observations) : '—'), ui('td', observed && point.observations > 0 ? count(point.errors) : '—'),
        ui('td', point.errorRatePercent == null ? '—' : percent(point.errorRatePercent)),
        ui('td', observed ? count(point.latencySamples) : '—'),
        ui('td', point.p95Ms == null ? '—' : (point.p95Overflow ? '>' : '≤') + milliseconds(point.p95Ms)),
        ui('td', instant(point.lastObservedAt)),
      ]);
    })),
  ]));
}

export const PerformanceHistoryView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const policy = cell(null);
    const result = cell(null);
    const filters = mutable({ from: '', to: '', protocol: 'HTTP', node: '', width: '', error: '' });
    const refresh = useTimelineRefresh(signal, load, () => policy.value?.enabled ? Math.max(2000, policy.value.settings.pollIntervalMs) : 0);
    let offset = 0;

    async function load(requestSignal, mode) {
      const settings = policy.value.settings;
      const seconds = Number(filters.width);
      const step = seconds * 1000;
      if (mode === 'live') {
        const now = Math.floor((Date.now() + offset) / 1000) * 1000;
        filters.from = localInput(Math.ceil(now / step) * step - Math.min(18, settings.maxQueryBuckets) * step);
        filters.to = localInput(now);
      }
      const start = Date.parse(filters.from + 'Z');
      const end = Date.parse(filters.to + 'Z');
      const from = Math.floor(start / step) * step;
      const to = Math.ceil(end / step) * step;
      if (!Number.isFinite(from) || !Number.isFinite(to) || start >= end || end > Date.now() || (to - from) / step > settings.maxQueryBuckets) {
        filters.error = 'Choose a valid UTC range within the bucket limit.';
        return;
      }
      filters.error = '';
      try {
        const query = new URLSearchParams({ fromMs: from, toMs: to, resolutionSeconds: seconds, protocol: filters.protocol });
        if (filters.node) query.set('sourceNodeId', filters.node);
        const data = await get('traffic/performance?' + query, requestSignal);
        if (!requestSignal.aborted) result.value = data;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) filters.error = failure.status === 503
          ? 'Performance history storage is unavailable.' : 'Could not query performance history. Check the range and node.';
      }
    }

    whenMounted(async () => {
      try {
        policy.value = await get('traffic/performance');
        if (!policy.value.enabled || signal.aborted) return;
        const current = policy.value;
        offset = Math.min(0, current.observedAt - Date.now());
        filters.width = String(current.settings.tiers[0].resolutionSeconds);
        if (!current.settings.httpEnabled) filters.protocol = 'EVENTBUS';
        refresh.refresh();
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) filters.error = 'Could not load performance settings.';
      }
    });
    function input(name) {
      return ui('input', { type: 'datetime-local', step: 1, required: true, value: filters[name],
        onInput: event => { refresh.setMode('fixed'); filters[name] = event.target.value; } });
    }
    function update(key, value) {
      filters[key] = value;
      result.value = null;
      if (refresh.mode.value !== 'fixed') refresh.refresh();
    }
    return () => {
      const current = policy.value;
      const data = result.value;
      return ui('div', { class: 'data-page traffic-page history-page' }, [
        actionBar(observation(current?.observedAt, 'Inventory observed'), [props.renderModes?.()]),
        ui('section', { class: 'data-panel history-panel performance-history', 'aria-labelledby': 'performance-history-heading' }, [
          ui('div', { class: 'data-toolbar' }, [ui('h2', { id: 'performance-history-heading' }, 'Traffic performance'),
            current?.enabled && timelineRefreshControl(refresh)]),
          errorMessage(filters.error),
          !current && !filters.error && ui('p', { class: 'data-empty' }, 'Loading performance history…'),
          current && !current.enabled && ui('p', { class: 'data-empty' }, 'Performance history is disabled in Management.'),
          current?.enabled && ui('form', { class: 'history-controls', onSubmit: event => { event.preventDefault(); refresh.refresh(); } }, [
            field('Start (UTC)', input('from')), field('End (UTC)', input('to')),
            field('Bucket size', select(filters.width, current.settings.tiers.map(tier => [String(tier.resolutionSeconds), duration(tier.resolutionSeconds)]),
              value => update('width', value))),
            field('Protocol', select(filters.protocol, [['HTTP', 'HTTP'], ['EVENTBUS', 'EventBus']], value => update('protocol', value))),
            field('Reporting node', select(filters.node, [['', 'All reporting nodes'], ...current.nodes.map(node =>
              [node.nodeId, node.active ? node.name : 'Previous instance · ' + node.nodeId.slice(-8)])], value => update('node', value))),
            ui('button', { type: 'submit', class: 'data-button', disabled: refresh.loading.value }, 'Apply range'),
          ]),
          data && ui('p', { class: 'observation performance-contract' }, data.protocol === 'HTTP'
            ? 'HTTP listener · Decoded request to completed response write. HTTP 5xx are errors. 4xx count as observations. The all-node view counts gateway and backend listeners separately.'
            : 'Receiving consumer · Entry to first terminal reply attempt. Failed replies are errors. Deliveries without a terminal reply have no sample.'),
          data && (data.sourceState === 'disabled' || !data.enabled) && ui('p', { class: 'data-empty' }, 'Collection for this protocol is disabled for this selection.'),
          data?.sourceState === 'unknown' && ui('p', { class: 'data-empty' }, 'No performance source report for this node.'),
          data && (['disk_error', 'budget_rejected', 'poll_error', 'partial'].includes(data.collectionState) || data.impactTrackingLimited)
            && ui('p', { class: 'data-notice data-warning' }, 'Collection is incomplete. The charts use committed observations.'),
          data?.enabled && data.buckets.length > 0 && [
            ui('div', { class: 'performance-charts' }, [
              graph(data.buckets, data.protocol, 'errorRatePercent', 'Error rate (%)', percent),
              graph(data.buckets, data.protocol, 'p95Ms', 'Approximate p95 latency (ms)', milliseconds),
            ]),
            ui('p', { class: 'observation' }, 'p95 uses the upper bound of the latency bin. Partial coverage is shown in amber.'),
            observations(data.buckets),
          ],
        ]),
      ]);
    };
  },
};
