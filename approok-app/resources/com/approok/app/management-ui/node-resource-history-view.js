import { cell, mutable, onChangeOf, ui, whenMounted } from './management-dom.js';
import { count, errorMessage, stateBadge, tablePanel, timelineRefreshControl, useManagementData, useTimelineRefresh } from './management-view.js';

const metrics = {
  JVM_CPU: ['Process CPU', '%', '#1767c4'], HEAP_USED: ['Heap used', 'B', '#1767c4'],
  HEAP_COMMITTED: ['Heap committed', 'B', '#854ba5'], HEAP_MAX: ['Heap max', 'B', '#955519'],
  ENV_CPU: ['Environment CPU', '%', '#1767c4'], RAM_USED: ['RAM used', 'B', '#1767c4'], RAM_TOTAL: ['RAM total', 'B', '#854ba5'],
  GC_COUNT: ['GC pauses', 'count', '#1767c4'], GC_TOTAL: ['Total pause time', 'ms', '#1767c4'],
  GC_LONGEST: ['Longest pause', 'ms', '#854ba5'],
};
const decimals = new Intl.NumberFormat(undefined, { maximumFractionDigits: 2 });
const pauseDuration = new Intl.NumberFormat(undefined, { maximumFractionDigits: 6 });
const dateLabel = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' });
const axisTime = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
const axisDate = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric', hour: '2-digit', hourCycle: 'h23' });
const utcInput = ms => new Date(ms).toISOString().slice(0, 19);
const asUTC = value => Date.parse(value + 'Z');
const time = ms => Number.isFinite(ms) ? ui('time', { datetime: new Date(ms).toISOString() }, dateLabel.format(ms) + ' UTC') : '—';

function amount(value, unit) {
  if (!Number.isFinite(value)) return '—';
  if (unit === '%') return decimals.format(value) + '%';
  if (unit === 'ms') return pauseDuration.format(value) + ' ms';
  if (unit === 'count') return decimals.format(value);
  const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB'];
  let step = 0;
  while (value >= 1024 && step < units.length - 1) { value /= 1024; step++; }
  return decimals.format(value) + ' ' + units[step];
}

function tierLabel(seconds) {
  if (seconds % 3600 === 0) return seconds / 3600 + ' h';
  if (seconds % 60 === 0) return seconds / 60 + ' min';
  return seconds + ' s';
}

function summary(points, metric) {
  let samples = 0;
  let total = 0;
  let peak = null;
  let last = null;
  let missing = 0;
  let partial = 0;
  for (const point of points) {
    const entry = point.metrics[metric];
    if (!entry) { missing++; continue; }
    samples += entry.count;
    total += entry.average * entry.count;
    peak = Math.max(peak ?? entry.peak, entry.peak);
    if (!last || entry.measuredAt >= last.measuredAt) last = entry;
    if (entry.partial) partial++;
  }
  return { samples, average: samples ? total / samples : null, peak, last, missing, partial };
}

const ResourceChart = {
  defaults: { aggregate: 'average' },
  initialize(props) {
    const canvas = cell(null);
    function draw() {
      const element = canvas.value;
      if (!element?.clientWidth || !props.points.length) return;
      const width = element.clientWidth;
      const height = element.clientHeight;
      const ratio = Math.min(devicePixelRatio || 1, 2);
      element.width = Math.ceil(width * ratio);
      element.height = Math.ceil(height * ratio);
      const ctx = element.getContext('2d');
      ctx.scale(ratio, ratio);
      ctx.font = '11px ' + getComputedStyle(element).fontFamily;
      const unit = metrics[props.series[0]][1];
      const minimum = unit === 'ms' ? 0.001 : 1;
      const highest = Math.max(minimum, ...props.points.flatMap(point => props.series.map(key => point.metrics[key]?.average ?? 0)));
      const max = unit === '%' ? [1, 5, 10, 25, 50, 100].find(mark => mark >= highest) ?? 100 : highest;
      const left = Math.max(53, ctx.measureText(amount(max, unit)).width + 12);
      const right = width - 9;
      const bottom = height - 24;
      const step = (width - left - 9) / props.points.length;
      const x = index => left + (index + 0.5) * step;
      const y = value => bottom - value / max * (bottom - 13);
      ctx.textBaseline = 'middle';
      for (const fraction of [0, 0.5, 1]) {
        const at = y(fraction * max);
        ctx.fillStyle = '#48645b';
        ctx.fillText(amount(fraction * max, unit), 3, at);
        ctx.fillStyle = '#dce7e2';
        ctx.fillRect(left, at, width - left - 8, 1);
      }
      const from = props.points[0].fromMs;
      const to = props.points.at(-1).toMs;
      const axis = to - from >= 86400000 ? axisDate : axisTime;
      ctx.fillStyle = '#48645b';
      ctx.fillText(axis.format(from), left, height - 10);
      ctx.textAlign = 'right';
      ctx.fillText(axis.format(to), right, height - 10);
      for (const key of props.series) {
        let previous;
        ctx.lineWidth = 1.8;
        ctx.strokeStyle = ctx.fillStyle = metrics[key][2];
        props.points.forEach((point, index) => {
          const value = point.metrics[key];
          if (!value) { previous = null; return; }
          const current = { x: x(index), y: y(value.average), partial: value.partial };
          if (previous) {
            ctx.setLineDash(previous.partial || current.partial ? [4, 4] : []);
            ctx.beginPath(); ctx.moveTo(previous.x, previous.y); ctx.lineTo(current.x, current.y); ctx.stroke();
          }
          ctx.beginPath(); ctx.arc(current.x, current.y, current.partial ? 2.4 : 2, 0, 2 * Math.PI); ctx.fill();
          previous = current;
        });
      }
    }
    onChangeOf(canvas, (element, _, onCleanup) => {
      if (!element) return;
      const observer = new ResizeObserver(draw);
      observer.observe(element);
      draw();
      onCleanup(() => observer.disconnect());
    }, { flush: 'post' });
    onChangeOf(() => props.points, draw, { flush: 'post' });
    return () => ui('canvas', { bind: canvas, class: 'resource-history-chart', role: 'img', 'aria-label': [props.title, props.aggregate, 'per UTC bucket'].filter(Boolean).join(' ') });
  },
};

function chart(title, points, series) {
  const values = series.map(key => [key, summary(points, key)]);
  return ui('div', { class: 'resource-history-plot' }, [
    ui('h4', title),
    values.some(([, row]) => row.samples) ? ui(ResourceChart, { title, points, series })
      : ui('p', { class: 'data-empty' }, 'No samples in this range.'),
    tablePanel(title + ' values', ui('table', { class: 'resource-table resource-history-table' }, [
      ui('thead', ui('tr', ['Metric', 'Average', 'Peak', 'Last sample', 'Samples', 'Bucket coverage'].map(label => ui('th', { scope: 'col' }, label)))),
      ui('tbody', values.map(([key, row]) => {
        const [name, unit] = metrics[key];
        return ui('tr', { key }, [ui('th', { scope: 'row' }, [ui('span', { class: 'resource-history-key', 'data-metric': key }), name]),
          ui('td', amount(row.average, unit)), ui('td', amount(row.peak, unit)),
          ui('td', row.last ? [amount(row.last.last, unit), ui('div', { class: 'observation' }, time(row.last.measuredAt))] : '—'),
          ui('td', count(row.samples)), ui('td', `${row.partial} partial · ${row.missing} missing`)]);
      })),
    ])),
  ]);
}

export function gcHistory(points, source, headingId = 'resource-gc-heading') {
  const anyData = points.some(point => point.gc);
  const messages = {
    disabled: 'GC pause collection is disabled.',
    unsupported: 'GC pause events are unsupported by this node.',
    unavailable: 'The node’s GC event stream is unavailable.',
    missing: 'No GC stream report from the node.',
    waiting: 'Waiting for confirmed GC stream coverage.',
    partial: 'Some GC observations could not be collected.',
  };
  const chartPoints = points.map(point => {
    const gc = point.gc;
    const value = average => ({ average, partial: gc.lateDataLost || gc.observedSeconds < gc.expectedSeconds });
    const measured = gc && Number.isFinite(gc.count);
    return { ...point, metrics: measured
      ? { GC_COUNT: value(gc.count), GC_TOTAL: value(gc.totalMs), GC_LONGEST: value(gc.longestMs) } : {} };
  });
  return ui('section', { class: 'resource-history-family', 'aria-labelledby': headingId }, [
    ui('h3', { id: headingId }, 'JVM GC pauses'),
    messages[source.gcState] && ui('p', { class: 'data-empty' }, messages[source.gcState]),
    !anyData && !messages[source.gcState] && ui('p', { class: 'data-empty' }, 'No GC observations in this range.'),
    anyData && [
      ui('p', { class: 'observation' }, 'Pauses are grouped by when they end. Dashed segments have partial coverage.'),
      ui('h4', 'Pause count'),
      ui(ResourceChart, { points: chartPoints, series: ['GC_COUNT'], title: 'GC pause count', aggregate: '' }),
      ui('h4', 'Pause duration'),
      ui(ResourceChart, { points: chartPoints, series: ['GC_TOTAL', 'GC_LONGEST'], title: 'Total and longest GC pause duration', aggregate: '' }),
      ui('ul', { class: 'resource-gc-legend' }, ['GC_TOTAL', 'GC_LONGEST'].map(key =>
        ui('li', { key }, [ui('span', { class: 'resource-history-key', 'data-metric': key }), metrics[key][0]]))),
      tablePanel('GC pauses by bucket', ui('table', { class: 'resource-table resource-history-table' }, [
        ui('thead', ui('tr', ['UTC bucket', 'Pauses', 'Total pause time', 'Longest pause', 'Observed'].map(label => ui('th', { scope: 'col' }, label)))),
        ui('tbody', points.map(point => {
          const gc = point.gc;
          const complete = gc && !gc.lateDataLost && gc.observedSeconds === gc.expectedSeconds;
          const known = Number.isFinite(gc?.count);
          const coverage = complete ? 'complete' : gc ? 'partial' : 'missing';
          return ui('tr', { key: point.fromMs, 'data-coverage': coverage }, [
            ui('th', { scope: 'row' }, time(point.fromMs)), ui('td', known ? count(gc.count) : '—'),
            ui('td', known ? amount(gc.totalMs, 'ms') : '—'), ui('td', known ? amount(gc.longestMs, 'ms') : '—'),
            ui('td', gc ? gc.observedSeconds + ' / ' + gc.expectedSeconds + ' s' + (gc.lateDataLost ? ' · Late data lost' : complete ? '' : ' · Partial') : 'Missing'),
          ]);
        }).reverse()),
      ])),
    ],
  ]);
}

function family(title, enabled, points, group, source) {
  const note = source.state === 'waiting' || source.state === 'missing' ? 'Waiting for the node measurement settings.'
    : source.active ? 'This measurement group is disabled for resource history.' : 'This node instance has no retained samples for this group.';
  return ui('section', { class: 'resource-history-family' }, [ui('h3', title),
    enabled ? group.map(([heading, keys]) => chart(heading, points, keys))
      : ui('p', { class: 'data-empty' }, note),
  ]);
}

function inputField(label, attrs) { return ui('label', { class: 'history-field' }, [ui('span', label), ui('input', attrs)]); }
function selectField(label, value, options, change, disabled) {
  return ui('label', { class: 'history-field' }, [ui('span', label), ui('select', { value, disabled, onChange: event => change(event.target.value) },
    options.map(([key, title]) => ui('option', { key, value: key }, title)))]);
}

export const NodeResourceHistoryView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const settings = cell(null);
    const result = cell(null);
    const state = mutable({ from: '', to: '', width: '', instance: props.nodeId, error: '' });
    const refresh = useTimelineRefresh(signal, query, () => settings.value?.enabled
      ? Math.max(2000, settings.value.settings.pollIntervalMs) : 0);

    async function query(requestSignal, mode) {
      const width = Number(state.width) * 1000;
      if (mode === 'live') {
        const now = Math.floor(Date.now() / 1000) * 1000;
        state.from = utcInput(Math.ceil(now / width) * width - Math.min(settings.value.settings.maxQueryBuckets, 18) * width);
        state.to = utcInput(now);
        state.instance = props.nodeId;
      }
      const start = asUTC(state.from);
      const end = asUTC(state.to);
      const from = Math.floor(start / width) * width;
      const to = Math.ceil(end / width) * width;
      if (!Number.isFinite(from) || !Number.isFinite(to) || end <= start || end > Date.now()
        || (to - from) / width > settings.value.settings.maxQueryBuckets) {
        state.error = 'Choose a valid UTC range within the bucket limit.';
        return;
      }
      state.error = '';
      try {
        const params = new URLSearchParams({ nodeId: state.instance, fromMs: from, toMs: to, resolutionSeconds: state.width });
        const data = await get('nodes/resource-history?' + params, requestSignal);
        if (!requestSignal.aborted) result.value = data;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) state.error = failure.status === 503
          ? 'Resource history storage is unavailable.' : 'Could not load the requested resource history.';
      }
    }

    whenMounted(async () => {
      try {
        settings.value = await get('nodes/resource-history?' + new URLSearchParams({ nodeId: props.nodeId }));
        if (!settings.value.enabled || signal.aborted) return;
        state.width = String(settings.value.settings.tiers[0].resolutionSeconds);
        refresh.refresh();
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) state.error = 'Could not load resource history settings.';
      }
    });
    return () => {
      const policy = settings.value;
      const latest = result.value;
      const source = latest?.source;
      const states = { waiting: ['Waiting for samples', 'neutral'], disabled: ['Disabled on this node', 'neutral'], missing: ['No source report', 'warning'],
        partial: ['Partial collection', 'warning'], reported: ['Reporting', 'good'], historical: ['Previous node instance', 'neutral'] };
      const instances = [props.nodeId, ...(latest?.instances ?? policy?.instances ?? []).map(item => item.nodeId)];
      const options = [...new Set(instances)].map(id => [id, id === props.nodeId ? 'Current node · ' + id.slice(-8) : 'Node instance · ' + id.slice(-8)]);
      return ui('section', { class: 'data-panel resource-history', 'aria-labelledby': 'resource-history-heading' }, [
        ui('h2', { id: 'resource-history-heading', tabindex: '-1' }, 'Resource history'),
        errorMessage(state.error),
        !policy && !state.error && ui('p', { class: 'data-empty' }, 'Loading resource history…'),
        policy && !policy.enabled && ui('p', { class: 'data-empty' }, 'Resource history is disabled in Management.'),
        policy?.enabled && ui('form', { class: 'history-controls', onSubmit: event => { event.preventDefault(); refresh.refresh(); } }, [
          inputField('Start (UTC)', { type: 'datetime-local', step: 1, value: state.from, onInput: event => { refresh.setMode('fixed'); state.from = event.target.value; } }),
          inputField('End (UTC)', { type: 'datetime-local', step: 1, value: state.to, onInput: event => { refresh.setMode('fixed'); state.to = event.target.value; } }),
          selectField('Bucket size', state.width, policy.settings.tiers.map(tier => [String(tier.resolutionSeconds), tierLabel(tier.resolutionSeconds)]), width => {
            state.width = width;
            if (refresh.mode.value === 'live') refresh.refresh();
          }),
          selectField('Node instance', state.instance, options, id => {
            if (id !== props.nodeId) refresh.setMode('fixed');
            state.instance = id;
            refresh.refresh();
          }, refresh.loading.value),
          ui('button', { type: 'submit', class: 'data-button', disabled: refresh.loading.value }, 'Apply range'),
          timelineRefreshControl(refresh),
        ]),
        source && ui('p', { class: 'observation resource-history-state' }, [stateBadge(...states[source.state]), 'Last sample ', time(source.lastMeasuredAt),
          latest.buckets.length > 0 && [' · ', time(latest.buckets[0].fromMs), ' → ', time(latest.buckets.at(-1).toMs)]]),
        ['disk_error', 'budget_rejected', 'poll_error'].includes(latest?.collectionState) && ui('p', { class: 'data-notice data-warning' },
          'Resource collection is limited. The display uses committed samples.'),
        source && source.state !== 'disabled' && (source.jvm || source.environment)
          && ui('p', { class: 'observation' }, 'Lines show sample-weighted bucket averages. Dashes mark partial buckets, and gaps mark missing measurements.'),
        source && family('JVM process', source.jvm && source.state !== 'disabled', latest.buckets, [['CPU', ['JVM_CPU']], ['Java heap', ['HEAP_USED', 'HEAP_COMMITTED', 'HEAP_MAX']]], source),
        source && gcHistory(latest.buckets, source),
        source && family('JVM-visible operating environment', source.environment && source.state !== 'disabled', latest.buckets,
          [['CPU', ['ENV_CPU']], ['RAM', ['RAM_USED', 'RAM_TOTAL']]], source),
      ]);
    };
  },
};
