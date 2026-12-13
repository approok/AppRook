import { cell, mutable, onChangeOf, ui, whenMounted } from './management-dom.js';
import { chartPalette, observeChart } from './management-metrics.js';
import { count, errorMessage, measurement, timelineRefreshControl, useManagementData, useTimelineRefresh } from './management-view.js';

const minute = 60_000;
const presets = [[5, '5 min'], [15, '15 min'], [60, '1 hour']];
const shortTime = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23' });
const dayTime = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' });
const inputTime = ms => new Date(ms).toISOString().slice(0, 19);
const parseTime = value => value ? Date.parse(value + 'Z') : NaN;

export function useDetailTimeline(signal, load, interval, { initialMinutes = 5, clock = Date.now, onPreset } = {}) {
  const minutes = cell(initialMinutes);
  const draft = mutable({ from: '', to: '' });
  const applied = cell(null);
  const error = cell('');
  const refresh = useTimelineRefresh(signal, async (requestSignal, mode) => {
    const now = Math.floor(clock() / 1000) * 1000;
    const fromMs = mode === 'live' ? now - minutes.value * minute : parseTime(draft.from);
    const toMs = mode === 'live' ? now : parseTime(draft.to);
    if (!Number.isFinite(fromMs) || !Number.isFinite(toMs) || fromMs < 0 || fromMs >= toMs || toMs > now) {
      error.value = 'Choose a valid UTC start and end in the past.';
      return;
    }
    if (mode === 'live') {
      draft.from = inputTime(fromMs);
      draft.to = inputTime(toMs);
    }
    error.value = '';
    const range = { fromMs, toMs, now };
    if (await load(requestSignal, range, mode) !== false && !requestSignal.aborted) applied.value = range;
  }, interval);

  function edit(key, value) {
    refresh.setMode('fixed');
    draft[key] = value;
  }

  function select(minutesValue) {
    if (minutes.value === minutesValue && refresh.mode.value === 'live') return;
    minutes.value = minutesValue;
    onPreset?.(minutesValue);
    refresh.setMode('live');
    refresh.refresh();
  }

  return { minutes, draft, applied, error, refresh, edit, select };
}

export function timelineControls(timeline, fields = []) {
  const { refresh } = timeline;
  return [
    ui('div', { class: 'node-timeline-controls detail-timeline-controls' }, [
      ui('div', { class: 'node-timeline-ranges', role: 'group', 'aria-label': 'Recent time range' },
        presets.map(([value, label]) => ui('button', {
          key: value, type: 'button', class: 'data-button',
          'aria-pressed': refresh.mode.value !== 'fixed' && timeline.minutes.value === value,
          onClick: () => timeline.select(value),
        }, label))),
      timelineRefreshControl(refresh),
    ]),
    ...timelineDateRange(timeline, fields),
  ];
}

export function timelineWindowSlider(timeline, id) {
  const selected = presets.findIndex(([value]) => value === timeline.minutes.value);
  const label = 'Last ' + presets[selected][1];
  const fixed = timeline.refresh.mode.value === 'fixed';
  return ui('div', { class: 'node-timeline-window' }, [
    ui('div', { class: 'node-timeline-window-heading' }, [
      ui('label', { for: id }, 'Chart time window'),
      ui('span', { id: id + '-display', class: 'observation' }, fixed ? 'Custom range' : label),
    ]),
    ui('input', { id, type: 'range', min: 0, max: presets.length - 1, step: 1, value: selected,
      'aria-valuetext': label, 'aria-describedby': fixed ? id + '-display' : null,
      onInput: event => timeline.select(presets[event.currentTarget.valueAsNumber][0]) }),
    ui('div', { class: 'node-timeline-window-ticks', 'aria-hidden': true },
      presets.map(([value, label]) => ui('span', { key: value }, label))),
  ]);
}

export function timelineDateRange(timeline, fields = []) {
  const { refresh, draft } = timeline;
  const input = (label, key) => ui('label', { class: 'history-field' }, [
    ui('span', label),
    ui('input', { type: 'datetime-local', step: 1, required: true, value: draft[key],
      onInput: event => timeline.edit(key, event.target.value) }),
  ]);
  return [
    ui('form', { class: 'history-controls', onSubmit: event => {
      event.preventDefault();
      refresh.setMode('fixed');
      refresh.refresh();
    } }, [
      input('Start (UTC)', 'from'), input('End (UTC)', 'to'), ...fields,
      ui('button', { type: 'submit', class: 'data-button', disabled: refresh.loading.value }, 'Apply range'),
    ]),
    errorMessage(timeline.error.value),
  ];
}

export function historyWindow(settings, range) {
  const choices = [];
  for (const tier of settings?.tiers ?? []) {
    const width = tier.resolutionSeconds * 1000;
    if (!(width > 0)) continue;
    const fromMs = Math.floor(range.fromMs / width) * width;
    const toMs = Math.ceil(range.toMs / width) * width;
    if ((toMs - fromMs) / width <= settings.maxQueryBuckets) choices.push({ fromMs, toMs, tier });
  }
  const selected = choices.find(choice => range.now - choice.fromMs <= choice.tier.retentionSeconds * 1000) ?? choices.at(-1);
  return selected && { fromMs: selected.fromMs, toMs: selected.toMs, resolutionSeconds: selected.tier.resolutionSeconds };
}

export function timelinePoints(buckets, range, reading) {
  const points = [];
  let previousEnd;
  for (const bucket of buckets ?? []) {
    if (bucket.toMs <= range.fromMs || bucket.fromMs >= range.toMs) continue;
    if (previousEnd < bucket.fromMs) points.push({ at: (previousEnd + bucket.fromMs) / 2, value: null });
    const point = reading(bucket);
    points.push({
      at: (Math.max(range.fromMs, bucket.fromMs) + Math.min(range.toMs, bucket.toMs)) / 2,
      value: point?.value ?? null,
      partial: point?.partial === true,
    });
    previousEnd = bucket.toMs;
  }
  return points;
}

// Resolve existing callers' series colors to the same theme tokens as their legends.
function seriesToken(color) {
  switch (color) {
    case '#087966': return '--series-2';
    case '#955519':
    case '#724399': return '--series-3';
    case '#a24529': return '--alert-ink';
    default: return '--series-1';
  }
}

function drawSeries(ctx, series, x, y, color) {
  ctx.strokeStyle = color;
  ctx.fillStyle = color;
  ctx.lineWidth = 1.8;
  let previous;
  for (const point of series.points) {
    if (!Number.isFinite(point.value)) {
      previous = null;
      continue;
    }
    const current = { x: x(point.at), y: y(point.value), partial: point.partial };
    if (previous) {
      ctx.setLineDash(previous.partial || current.partial ? [4, 3] : []);
      ctx.beginPath(); ctx.moveTo(previous.x, previous.y); ctx.lineTo(current.x, current.y); ctx.stroke();
    }
    ctx.beginPath(); ctx.arc(current.x, current.y, current.partial ? 2.3 : 1.8, 0, Math.PI * 2); ctx.fill();
    previous = current;
  }
  ctx.setLineDash([]);
}

export const TimelinePlot = {
  initialize(props) {
    const canvas = cell(null);

    function draw() {
      const element = canvas.value;
      if (!element?.clientWidth) return;
      const width = element.clientWidth;
      const height = element.clientHeight;
      const ratio = Math.min(devicePixelRatio || 1, 2);
      element.width = Math.round(width * ratio);
      element.height = Math.round(height * ratio);
      const ctx = element.getContext('2d');
      ctx.scale(ratio, ratio);
      const { fromMs, toMs } = props.range;
      const maximum = props.ceiling || Math.max(0.01, ...props.series.flatMap(line => line.points.map(point => point.value ?? 0)));
      const palette = chartPalette(element);
      ctx.font = palette.font;
      const values = [maximum, maximum / 2, 0].map(value => ({ value, label: props.format(value) }));
      const widest = Math.max(...values.map(tick => ctx.measureText(tick.label).width));
      const left = 5;
      const right = width - Math.min(width * 0.42, Math.max(68, Math.ceil(widest) + 12));
      const top = 12;
      const bottom = height - 25;
      const x = at => left + (at - fromMs) / (toMs - fromMs) * (right - left);
      const y = value => bottom - Math.max(0, Math.min(1, value / maximum)) * (bottom - top);
      const clock = toMs - fromMs >= 6 * 60 * minute ? dayTime : shortTime;
      ctx.strokeStyle = palette.grid;
      ctx.fillStyle = palette.text;
      ctx.textBaseline = 'middle';
      for (const { value, label } of values) {
        const position = y(value);
        ctx.beginPath(); ctx.moveTo(left, position); ctx.lineTo(right, position); ctx.stroke();
        ctx.fillText(label, right + 8, position, width - right - 9);
      }
      const ticks = [0, 0.5, 1].map(fraction => ({ fraction, label: clock.format(fromMs + fraction * (toMs - fromMs)) }));
      if (ticks.reduce((sum, { label }) => sum + ctx.measureText(label).width, 0) + 18 > right - left) ticks.splice(1, 1);
      ctx.textBaseline = 'top';
      for (const { fraction, label } of ticks) {
        const position = left + fraction * (right - left);
        ctx.beginPath(); ctx.moveTo(position, top); ctx.lineTo(position, bottom + 3); ctx.stroke();
        ctx.textAlign = fraction === 0 ? 'left' : fraction === 1 ? 'right' : 'center';
        ctx.fillText(label, position, bottom + 7, Math.max(1, (right - left) / 2 - 4));
      }
      for (const series of props.series) {
        drawSeries(ctx, series, x, y, palette.color(seriesToken(series.color)));
      }
    }

    observeChart(canvas, draw);
    onChangeOf(() => [props.series, props.range, props.ceiling, props.format], draw, { flush: 'post' });
    return () => {
      const points = props.series.flatMap(series => series.points).filter(point => Number.isFinite(point.value));
      const details = props.series.map(series => {
        const last = series.points.findLast(point => Number.isFinite(point.value));
        return series.label + ': ' + props.format(last?.value);
      }).join('. ');
      return ui('canvas', { bind: canvas, class: 'node-timeline-plot', role: 'img',
        'aria-label': props.label + '. ' + details + '. ' + shortTime.format(props.range.fromMs) + ' to ' + shortTime.format(props.range.toMs) + ' UTC',
        'data-samples': points.length });
    };
  },
};

export function timelineGraph({ title, range, series, format = count, ceiling, hint }) {
  const plotted = range && series.some(line => line.points.some(point => Number.isFinite(point.value)));
  return ui('div', { class: 'detail-timeline-graph' }, [
    ui('h3', title),
    hint && ui('p', { class: 'observation' }, hint),
    ui('ul', { class: 'detail-timeline-legend' }, series.map(line => {
      const last = line.points.findLast(point => Number.isFinite(point.value));
      return ui('li', { key: line.label }, [
        ui('span', { class: 'detail-timeline-swatch', style: { background: 'var(' + seriesToken(line.color) + ')' }, 'aria-hidden': 'true' }),
        ui('span', line.label),
        ui('strong', format(last?.value)),
      ]);
    })),
    plotted ? ui(TimelinePlot, { series, range, label: title, format, ceiling })
      : ui('p', { class: 'data-empty' }, 'No measurements in this range.'),
  ]);
}

const workloadSeries = {
  HTTP: ['Request rate', ' req/s', 'Requests on this listener · rolling 60 seconds', '#186390'],
  TCP: ['Transport throughput', ' KiB/s', 'Bytes read + written on this listener', '#955519'],
  CONSUMERS: ['Message rate', ' msg/s', 'Deliveries to this topic on the reporting node · rolling 60 seconds', '#724399'],
};

const performancePath = 'traffic/resource-performance';

function performanceEnabled(policy, protocol) {
  return policy?.enabled && (protocol === 'HTTP' ? policy.settings.httpEnabled : policy.settings.eventBusEnabled);
}

function performanceCharts(response, range, protocol) {
  const format = unit => value => measurement(value, unit);
  const plot = (title, metric, color, unit, hint, ceiling) => timelineGraph({
    title, range, hint, ceiling, format: format(unit),
    series: [{ label: title, color, points: timelinePoints(response?.buckets, range, bucket =>
      bucket.coverage !== 'missing' && { value: bucket[metric], partial: bucket.coverage === 'partial' }) }],
  });
  return [
    plot(protocol === 'HTTP' ? 'HTTP 5xx rate' : 'Delivery error rate', 'errorRatePercent', '#a24529', ' %',
      protocol === 'HTTP' ? 'HTTP 5xx responses among completed responses' : 'Errors among observed terminal outcomes', 100),
    plot('p95 latency', 'p95Ms', '#724399', ' ms', 'Approximate p95 from observed latency samples'),
  ];
}

const tcpHistoryNotices = {
  partial: 'TCP listener detail measurements are incomplete. The charts use committed measurements.',
  waiting: 'Waiting for TCP listener detail measurements.',
  sample_error: 'TCP listener detail sampling failed. The charts use committed measurements.',
  disk_error: 'TCP listener detail history has a storage error.',
  budget_rejected: 'TCP listener detail history exceeded its configured storage or series limit.',
  query_limited: 'This range exceeds the TCP listener detail query limit.',
};

function tcpSeries(response, range, metric, label, color) {
  return { label, color, points: timelinePoints(response?.buckets, range, bucket => bucket.tcp?.[metric]) };
}

function tcpConnectionCharts(response, range) {
  return [
    timelineGraph({ title: 'Active connections', range, hint: 'Average active connections on this listener',
      format: value => measurement(value, ' connections'),
      series: [tcpSeries(response, range, 'activeConnections', 'Active', '#186390')],
    }),
    timelineGraph({ title: 'Connection changes', range, hint: 'Connections opened and closed per bucket',
      series: [
        tcpSeries(response, range, 'openedConnections', 'Opened', '#087966'),
        tcpSeries(response, range, 'closedConnections', 'Closed', '#955519'),
      ],
    }),
  ];
}

export const WorkloadDetailTimeline = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const settings = cell(null);
    const performanceSettings = cell(null);
    const history = cell(null);
    const selectedNode = cell(props.sources[0]?.nodeId ?? '');
    const error = cell('');
    const performanceError = cell('');
    const protocol = { HTTP: 'HTTP', CONSUMERS: 'EVENTBUS' }[props.kind];
    const performanceSelector = protocol === 'HTTP' ? props.listenerId : props.resourceKey;
    const timeline = useDetailTimeline(signal, load, () => {
      if (!selectedNode.value) return 0;
      const tiers = [settings.value?.enabled && settings.value.tiers?.[0],
        performanceEnabled(performanceSettings.value, protocol) && performanceSettings.value.settings.tiers?.[0]];
      const intervals = tiers.filter(Boolean).map(tier => tier.resolutionSeconds * 1000);
      return intervals.length ? Math.max(2000, Math.min(...intervals)) : 0;
    });

    async function loadWorkload(requestSignal, range, nodeId) {
      try {
        settings.value ??= await get('nodes/workload-history', requestSignal);
        if (requestSignal.aborted || !settings.value.enabled) return null;
        const window = historyWindow(settings.value, range);
        if (!window) {
          error.value = 'This range exceeds the configured bucket limit.';
          return null;
        }
        const query = new URLSearchParams({ nodeId, kind: props.kind, key: props.resourceKey, ...window });
        if (props.historyKey) query.set('historyKey', props.historyKey);
        const response = await get('nodes/workload-history?' + query, requestSignal);
        if (requestSignal.aborted) return null;
        error.value = '';
        return response.enabled === false ? null : response;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) error.value = 'Could not load workload history.';
        return null;
      }
    }

    async function loadPerformance(requestSignal, range, nodeId) {
      if (!protocol || !performanceSelector) return null;
      try {
        performanceSettings.value ??= await get(performancePath, requestSignal);
        const policy = performanceSettings.value;
        if (requestSignal.aborted || !performanceEnabled(policy, protocol)) return null;
        const window = historyWindow(policy.settings, range);
        if (!window) {
          performanceError.value = 'This range exceeds the configured performance bucket limit.';
          return null;
        }
        const query = new URLSearchParams({ protocol, sourceNodeId: nodeId, ...window });
        query.set(protocol === 'HTTP' ? 'listenerId' : 'topic', performanceSelector);
        if (protocol === 'HTTP' && props.historyKey) query.set('historyKey', props.historyKey);
        const response = await get(performancePath + '?' + query, requestSignal);
        if (requestSignal.aborted) return null;
        performanceError.value = '';
        return response.enabled === false ? null : response;
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) {
          if (failure.status === 404 && !performanceSettings.value) performanceSettings.value = { enabled: false };
          else performanceError.value = 'Could not load error rate and latency history.';
        }
        return null;
      }
    }

    async function load(requestSignal, range) {
      const nodeId = selectedNode.value;
      if (!nodeId || !props.resourceKey) return false;
      const [response, outcomes] = await Promise.all([
        loadWorkload(requestSignal, range, nodeId), loadPerformance(requestSignal, range, nodeId),
      ]);
      if (requestSignal.aborted) return false;
      history.value = { range, response, outcomes };
      return true;
    }

    function chooseNode(nodeId) {
      if (selectedNode.value === nodeId) return;
      selectedNode.value = nodeId;
      history.value = null;
      timeline.refresh.refresh();
    }

    onChangeOf(() => props.sources, sources => {
      if (!sources.some(source => source.nodeId === selectedNode.value)) chooseNode(sources[0]?.nodeId ?? '');
    });
    whenMounted(timeline.refresh.refresh);

    return () => {
      const [label, unit, hint, color] = workloadSeries[props.kind];
      const { response, range, outcomes } = history.value ?? {};
      const policy = performanceSettings.value;
      const hasPerformance = performanceEnabled(policy, protocol);
      const hasHistory = settings.value?.enabled || hasPerformance;
      const tcpDetails = props.kind === 'TCP' && settings.value?.tcpListenerMetricsEnabled;
      const tcpNotice = tcpDetails && tcpHistoryNotices[response?.tcpCollectionState];
      const series = [{ label: tcpDetails ? 'Total' : label, color,
        points: timelinePoints(response?.buckets, range, bucket => bucket.resource) }];
      if (tcpDetails) series.push(
        tcpSeries(response, range, 'readKiBPerSecond', 'Read', '#186390'),
        tcpSeries(response, range, 'writeKiBPerSecond', 'Written', '#087966'),
      );
      const nodePicker = props.sources.length > 1 ? [ui('label', { class: 'history-field' }, [
        ui('span', 'Reporting node'),
        ui('select', { value: selectedNode.value, onChange: event => chooseNode(event.target.value) }, props.sources.map(source =>
          ui('option', { key: source.nodeId, value: source.nodeId }, props.sources.some(other =>
            other.nodeId !== source.nodeId && other.name === source.name) ? source.name + ' (' + source.nodeId + ')' : source.name || source.nodeId))),
      ])] : [];
      return ui('section', { class: 'data-panel detail-timeline', 'aria-label': 'Activity timeline' }, [
        ui('h3', 'Activity timeline'),
        errorMessage(error.value),
        errorMessage(performanceError.value),
        !settings.value && !error.value && ui('p', { class: 'data-empty' }, 'Loading history settings…'),
        !settings.value?.enabled && (!protocol || policy) && !hasHistory && props.resourceKey && selectedNode.value
          && ui('p', { class: 'data-empty' }, 'Activity history is disabled in Management.'),
        (!props.resourceKey || !selectedNode.value)
          && ui('p', { class: 'data-empty' }, 'No history source is available for this resource.'),
        hasHistory && props.resourceKey && selectedNode.value && [
          timelineControls(timeline, nodePicker),
          [response, outcomes].some(snapshot =>
            ['partial', 'disk_error', 'budget_rejected', 'poll_error'].includes(snapshot?.collectionState))
            && ui('p', { class: 'data-notice data-warning' }, 'Collection is incomplete. The charts use committed measurements.'),
          tcpNotice && ui('p', { class: 'data-notice data-warning', role: 'status' }, tcpNotice),
          outcomes?.impactTrackingLimited && ui('p', { class: 'data-notice data-warning' },
            'Some outcomes could not be tracked within the configured limits.'),
          outcomes?.sourceState === 'disabled' && ui('p', { class: 'data-empty' },
            'Performance collection is disabled on the selected node.'),
          outcomes?.buckets.some(bucket => bucket.p95Overflow) && ui('p', { class: 'observation' },
            'p95 values above the histogram bounds are shown at the upper limit.'),
          ui('div', { class: 'detail-timeline-graphs' }, [
            settings.value?.enabled && timelineGraph({ title: label, range, series, hint, format: value => measurement(value, unit) }),
            tcpDetails && tcpConnectionCharts(response, range),
            hasPerformance && performanceCharts(outcomes, range, protocol),
          ]),
        ],
      ]);
    };
  },
};
