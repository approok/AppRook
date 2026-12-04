import { cell, mutable, onChangeOf, ui, whenMounted } from './management-dom.js';
import { actionBar, count, errorMessage, observation, properties, stateBadge, tablePanel, timelineRefreshControl,
  useManagementData, useTimelineRefresh } from './management-view.js';

const metrics = {
  HTTP: { label: 'HTTP', unit: 'requests', reporter: 'sender' },
  EVENTBUS: { label: 'EventBus', unit: 'messages', reporter: 'receiver' },
  TCP: { label: 'TCP', unit: 'bytes', reporter: 'sender' },
};
const regions = new Intl.DisplayNames(undefined, { type: 'region', fallback: 'code' });
const countryName = code => code === 'PRIVATE' ? 'Private network' : code === 'UNKNOWN' ? 'Unknown country' : regions.of(code);
const utcInput = ms => new Date(ms).toISOString().slice(0, 19);
const utcTime = ms => utcInput(ms).replace('T', ' ') + ' UTC';
const utcMillis = value => /^\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?$/.test(value) ? Date.parse(value + 'Z') : NaN;
const time = ms => ui('time', { datetime: new Date(ms).toISOString() }, utcTime(ms));

function resolutionName(seconds) {
  if (seconds % 3600 === 0) return seconds / 3600 + (seconds === 3600 ? ' hour' : ' hours');
  if (seconds % 60 === 0) return seconds / 60 + ' min';
  return seconds + ' sec';
}

function field(label, control) {
  return ui('label', { class: 'history-field' }, [ui('span', label), control]);
}

function select(value, options, change) {
  return ui('select', { value, onChange: event => change(event.target.value) },
    options.map(([id, label]) => ui('option', { value: id, key: id }, label)));
}

function input(type, value, change, attrs = {}) {
  return ui('input', { type, value, ...attrs, onInput: event => change(event.target.value) });
}

function submit(loading, label) {
  return ui('button', { class: 'data-button data-button-primary', type: 'submit', disabled: loading }, loading ? 'Loading…' : label);
}

function warning(message) {
  return message && ui('p', { class: 'data-notice data-warning', role: 'status' }, message);
}

const impactLabels = { budget: 'budget rejected', late: 'late revision', disk: 'disk write failed' };

export function bucketRows(buckets, reporters, country = '', impacts = []) {
  const expected = new Set(reporters);
  const affected = new Map();
  const width = buckets.length ? buckets[0].endMs - buckets[0].startMs : 0;
  for (const impact of impacts) {
    if (!width || !expected.has(impact.nodeId)) continue;
    const start = Math.floor(impact.fromMs / width) * width;
    if (!affected.has(start)) affected.set(start, []);
    affected.get(start).push(impact);
  }
  return buckets.map(bucket => {
    const sources = bucket.sources.filter(row => expected.has(row.nodeId));
    const counts = sources.flatMap(row => row.counts.filter(item => !country || item.series.countryCode === country));
    const issues = [...(affected.get(bucket.startMs) ?? [])];
    const partial = issues.length || sources.length < expected.size || sources.some(row => row.partial);
    return {
      ...bucket,
      counts,
      issues,
      reporters: sources.length,
      expected: expected.size,
      status: sources.length === 0 ? 'missing' : partial ? 'partial' : 'reported',
      amount: sources.length === 0 ? null : counts.reduce((total, item) => total + item.total, 0),
    };
  });
}

export function reporterIds(buckets, activeIds, selected, countryOnly = false) {
  if (selected) return [selected];
  const ids = new Set(activeIds);
  for (const bucket of buckets) {
    for (const row of bucket.sources) {
      if (!countryOnly || row.counts.length) ids.add(row.nodeId);
    }
  }
  return [...ids];
}

export const HistoryChart = {
  initialize(props) {
    const canvas = cell(null);
    function draw() {
      const element = canvas.value;
      if (!element) return;
      const width = element.clientWidth;
      const height = element.clientHeight;
      if (!width || !height) return;
      const scale = Math.min(devicePixelRatio || 1, 2);
      element.width = Math.ceil(width * scale);
      element.height = Math.ceil(height * scale);
      const context = element.getContext('2d');
      context.scale(scale, scale);
      const style = getComputedStyle(element);
      context.font = '11px ' + style.fontFamily;
      const points = props.points;
      const max = Math.max(1, ...points.map(point => point.amount ?? 0));
      const format = props.format ?? count;
      const left = Math.ceil(context.measureText(format(max)).width) + 14;
      const right = width - 7;
      const top = 12;
      const bottom = height - 14;
      const step = (right - left) / points.length;
      context.textBaseline = 'middle';
      for (const fraction of [0, 0.5, 1]) {
        const y = Math.round(bottom - fraction * (bottom - top)) + 0.5;
        context.fillStyle = '#4b665f';
        context.fillText(format(max * fraction), 3, y);
        context.fillStyle = '#dce8e4';
        context.fillRect(left, y, right - left, 1);
      }
      const color = style.getPropertyValue('--traffic-series').trim() || '#1767c4';
      points.forEach((point, index) => {
        const x = left + index * step;
        const barWidth = Math.max(1, step - Math.min(3, step / 4));
        const barHeight = point.amount == null ? 3 : Math.max(2, (bottom - top) * point.amount / max);
        context.fillStyle = point.status === 'missing' ? '#ccd8d4' : point.status === 'partial' ? '#9b5e1a' : color;
        context.fillRect(x, bottom - barHeight, barWidth, barHeight);
      });
    }
    onChangeOf(canvas, (element, _, onCleanup) => {
      if (!element) return;
      const observer = new ResizeObserver(draw);
      observer.observe(element);
      draw();
      onCleanup(() => observer.disconnect());
    }, { flush: 'post' });
    onChangeOf(() => [props.points, props.metric], draw, { flush: 'post' });
    return () => ui('canvas', { bind: canvas, class: 'history-chart', role: 'img', 'aria-label': props.label,
      'data-protocol': props.metric }, 'Exact bucket values are available in Bucket details.');
  },
};

function bucketTable(points, unit, name) {
  return ui('details', { class: 'history-details' }, [
    ui('summary', 'Bucket details'),
    tablePanel('History buckets', ui('table', { class: 'resource-table history-table' }, [
      ui('thead', ui('tr', ['Bucket start (UTC)', 'Coverage', 'Reporters', 'Reported ' + unit].map(label => ui('th', { scope: 'col' }, label)))),
      ui('tbody', points.map(point => ui('tr', { key: point.startMs, 'data-coverage': point.status }, [
        ui('th', { scope: 'row' }, time(point.startMs)),
        ui('td', [point.status === 'missing' ? 'Missing' : point.status === 'partial' ? 'Partial' : point.finalized ? 'Reported' : 'Provisional',
          point.issues.length > 0 && ui('details', { class: 'history-details' }, [
            ui('summary', count(point.issues.length) + ' affected reports'),
            ui('ul', point.issues.map(issue => ui('li', { key: [issue.fromMs, issue.nodeId, issue.reason].join(':') },
              [name(issue.nodeId) + ' · ' + (impactLabels[issue.reason] ?? 'collection failure') + ' · ', time(issue.fromMs), ' → ', time(issue.toMs)]))),
          ])]),
        ui('td', point.reporters + ' / ' + point.expected),
        ui('td', count(point.amount)),
      ]))),
    ])),
  ]);
}

function collectionNotice(response) {
  const state = response.collection.state;
  if (state === 'disk_error') return 'A trend disk write failed. The totals use committed data.';
  if (state === 'budget_rejected') return 'The trend store reached its disk budget. The totals use committed data.';
  if (state === 'partial') return 'Some nodes could not report in the most recent collection.';
  if (state === 'poll_error') return 'The most recent trend collection failed.';
  if (state === 'warming_up') return 'The trend collector is starting.';
  return '';
}

function timeline(points, response, unit, metric, name) {
  const reported = points.filter(point => point.status !== 'missing');
  const partial = reported.filter(point => point.status === 'partial').length;
  const missing = points.length - reported.length;
  const hasImpact = points.some(point => point.issues.length);
  const failed = ['disk_error', 'budget_rejected'].includes(response.collection.state);
  return [
    warning(collectionNotice(response)),
    (hasImpact || failed || response.history.impactTrackingLimited) && ui('p', { class: 'observation' }, [
      hasImpact ? 'Known affected buckets are marked in Bucket details. ' : 'The affected intervals are unknown for this selection. ',
      response.history.impactTrackingLimited ? 'The impact list is limited. ' : '',
      ui('a', { href: '#telemetry-health' }, 'Telemetry Health'),
    ]),
    reported.length ? [
      properties([
        ['Reported ' + unit, count(reported.reduce((sum, point) => sum + point.amount, 0))],
        ['Bucket coverage', `${count(reported.length - partial)} reported · ${count(partial)} partial · ${count(missing)} missing`],
      ]),
      ui(HistoryChart, { points, metric, label: 'Reported ' + unit + ' per bucket. Exact values in Bucket details.' }),
      ui('p', { class: 'history-legend observation' }, [
        ui('span', { 'data-protocol': metric }, 'Reported'), ui('span', { 'data-coverage': 'partial' }, 'Partial'),
        ui('span', { 'data-coverage': 'missing' }, 'Missing'),
      ]),
    ] : ui('p', { class: 'data-empty', role: 'status' },
      'No closed buckets were reported in this range. New data appears after a bucket closes and is collected.'),
    bucketTable(points, unit, name),
  ];
}

function routeSummary(points, name, unit) {
  const routes = new Map();
  for (const point of points) {
    for (const { series, total } of point.counts) {
      const key = JSON.stringify([series.fromNodeId, series.toNodeId]);
      const route = routes.get(key) ?? { key, from: name(series.fromNodeId), to: name(series.toNodeId), amount: 0 };
      route.amount += total;
      routes.set(key, route);
    }
  }
  if (!routes.size) return null;
  return ui('details', { class: 'history-details' }, [
    ui('summary', 'Busiest reported routes'),
    ui('ul', { class: 'history-route-list' }, [...routes.values()].sort((a, b) => b.amount - a.amount).slice(0, 8)
      .map(route => ui('li', { key: route.key }, [ui('span', route.from + ' → ' + route.to), ui('strong', count(route.amount) + ' ' + unit)]))),
  ]);
}

function ipEstimate(result) {
  const states = {
    ok: ['Reported', 'good'], partial: ['Partial coverage', 'warning'], missing: ['No coverage', 'neutral'],
    expired: ['Outside retention', 'neutral'], incompatible: ['Incompatible profiles', 'danger'], disabled: ['Disabled', 'neutral'],
  };
  const notices = {
    budget_rejected: 'The IP checkpoint reached its disk budget. This result uses committed data. The affected periods are unknown.',
    disk_error: 'The IP checkpoint could not be written. This result uses committed data. The affected periods are unknown.',
    poll_error: 'The most recent IP collection failed.', warming_up: 'The IP collector is starting.',
  };
  return ui('div', { class: 'history-estimate', 'data-status': result.status }, [
    warning(notices[result.collectionStatus]),
    ui('div', { class: 'history-estimate-line', role: 'status' }, [
      Number.isFinite(result.estimate) && ui('strong', { class: 'history-estimate-value' }, (result.approximate ? '≈ ' : '') + count(result.estimate)),
      ui('span', result.period + ' · ' + (result.scope === 'gateway' ? 'Gateway' : 'Cluster')),
      stateBadge(...(states[result.status] ?? ['Unavailable', 'neutral'])),
    ]),
    result.approximate && Number.isFinite(result.estimate) && ui('p', { class: 'observation' },
      'Estimated unique IPs · ' + result.observedGateways + ' / ' + result.expectedGateways + ' Gateways reported'),
    result.status === 'incompatible' && ui('p', { class: 'data-empty' }, 'The Gateway reports use different calendar, key or precision profiles.'),
    result.status === 'partial' && ui('p', { class: 'data-empty' }, 'Some of this period is outside the observed Gateway coverage.'),
  ]);
}

export const TrafficHistoryView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const config = cell(null);
    const knownNodes = cell(new Map());
    const failure = cell('');
    const invalid = cell('');
    const form = mutable({ from: '', to: '', width: '', protocol: 'HTTP', reporter: '' });
    const selectedGateway = cell('');
    const country = cell('');
    const ip = mutable({ grain: 'daily', period: '', scope: '' });
    const trend = mutable({ loading: false, error: '', result: null, selection: null });
    const ingress = mutable({ loading: false, error: '', result: null, selection: null });
    const estimates = mutable({ loading: false, error: '', result: null });
    let range;
    let filters;
    let clockOffset = 0;
    const refresh = useTimelineRefresh(signal, loadRange, () => config.value?.trends
      ? Math.max(5000, config.value.trends.pollIntervalMs ?? 5000) : 0);

    function name(id) { return knownNodes.value.get(id) || id; }

    async function request(state, path, selection, unavailable, requestSignal = signal, keepPrevious = false) {
      state.controller?.abort();
      const controller = new AbortController();
      state.controller = controller;
      const linked = AbortSignal.any([requestSignal, controller.signal]);
      state.loading = true;
      state.error = '';
      if (!keepPrevious) {
        state.result = null;
        state.selection = selection;
      }
      try {
        const response = await get(path, linked);
        if (linked.aborted) return;
        const names = new Map(knownNodes.value);
        for (const bucket of response.history?.buckets ?? []) {
          for (const node of bucket.sources) {
            if (!names.has(node.nodeId)) names.set(node.nodeId, node.nodeId);
          }
        }
        knownNodes.value = names;
        state.selection = selection;
        state.result = response;
      } catch (error) {
        if (!linked.aborted && error.status !== 401) {
          state.error = error.data?.detail ?? (error.status === 503 ? unavailable : error.status === 400
            ? 'Check the requested period.' : 'Could not load this history. Try again.');
        }
      } finally {
        if (state.controller === controller && !signal.aborted) state.loading = false;
      }
    }

    function loadTrend(state, metric, reporter, requestSignal) {
      const query = new URLSearchParams({ fromMs: range.from, toMs: range.to, resolutionSeconds: range.width, metric });
      if (reporter) query.set('sourceNodeId', reporter);
      const keepPrevious = state.selection?.metric === metric && state.selection.reporter === reporter && state.selection.width === range.width;
      return request(state, 'traffic/trends?' + query, { ...range, metric, reporter }, 'The traffic trend store could not be read.',
        requestSignal, keepPrevious);
    }

    function applyRange(event) {
      event.preventDefault();
      filters = { width: Number(form.width), protocol: form.protocol, reporter: form.reporter };
      refresh.refresh();
    }

    async function loadRange(requestSignal, mode) {
      const { width, protocol, reporter } = filters;
      const policy = config.value.trends;
      const ms = width * 1000;
      if (mode === 'live') {
        const now = Math.floor((Date.now() + clockOffset) / 1000) * 1000;
        form.from = utcInput(Math.ceil(now / ms) * ms - Math.min(policy.maxQueryBuckets, 30) * ms);
        form.to = utcInput(now);
      }
      const from = utcMillis(form.from);
      const to = utcMillis(form.to);
      if (!Number.isFinite(from) || !Number.isFinite(to) || from < 0 || to <= from || to > Date.now()) {
        invalid.value = 'Enter a UTC start and end with the end after the start and no later than now.';
        return;
      }
      const start = Math.floor(from / ms) * ms;
      const end = Math.ceil(to / ms) * ms;
      const limit = policy.maxQueryBuckets;
      if ((end - start) / ms > limit) {
        invalid.value = 'This range exceeds ' + count(limit) + ' buckets. Shorten the range or choose a wider bucket.';
        return;
      }
      invalid.value = '';
      range = { from: start, to: end, width };
      await Promise.all([loadTrend(trend, protocol, reporter, requestSignal),
        loadTrend(ingress, 'GATEWAY_REQUESTS', selectedGateway.value, requestSignal)]);
    }

    function applyIp(event) {
      event?.preventDefault();
      const params = new URLSearchParams({ grain: ip.grain, period: ip.period });
      if (ip.scope) params.set('gatewayId', ip.scope);
      request(estimates, 'traffic/unique-ip?' + params, null, 'The unique IP checkpoint could not be read.');
      if (event) get('traffic/history-capabilities').then(response => {
        if (signal.aborted) return;
        const names = new Map(knownNodes.value);
        for (const node of response.nodes) names.set(node.nodeId, node.name || node.nodeId);
        knownNodes.value = names;
        config.value = response;
      }).catch(() => { /* The estimate request reports its own errors. */ });
    }

    function chooseGrain(grain) {
      ip.grain = grain;
      ip.period = grain === 'daily' ? config.value.uniqueIp.today : config.value.uniqueIp.thisMonth;
    }

    whenMounted(async () => {
      try {
        const response = await get('traffic/history-capabilities');
        if (signal.aborted) return;
        config.value = response;
        clockOffset = Math.min(0, response.observedAt - Date.now());
        knownNodes.value = new Map(response.nodes.map(node => [node.nodeId, node.name || node.nodeId]));
        if (response.trends) {
          const tier = response.trends.tiers[0];
          form.width = String(tier.resolutionSeconds);
          filters = { width: tier.resolutionSeconds, protocol: form.protocol, reporter: form.reporter };
          refresh.refresh();
        }
        if (response.uniqueIp) {
          chooseGrain(response.uniqueIp.dailyEnabled ? 'daily' : 'monthly');
          applyIp();
        }
      } catch (error) {
        if (!signal.aborted && error.status !== 401) failure.value = 'Could not load the traffic history settings.';
      }
    });

    function trendPanel() {
      const policy = config.value.trends;
      if (!policy) return ui('p', { class: 'data-empty' }, 'Traffic trends are disabled.');
      const nodes = [['', 'All reporting nodes'], ...[...knownNodes.value].sort((a, b) => a[1].localeCompare(b[1]))];
      const selection = trend.selection;
      const metric = metrics[selection?.metric ?? form.protocol];
      const result = trend.result;
      const buckets = result?.history.buckets ?? [];
      const reporters = reporterIds(buckets, config.value.nodes.map(node => node.nodeId), selection?.reporter);
      const points = bucketRows(buckets, reporters, '', result?.history.impacts);
      return ui('section', { class: 'data-panel history-panel', 'aria-labelledby': 'history-trend-heading', 'aria-busy': trend.loading }, [
        ui('div', { class: 'data-toolbar' }, [
          ui('h2', { id: 'history-trend-heading' }, 'Traffic history'),
          timelineRefreshControl(refresh),
        ]),
        ui('form', { class: 'history-controls', onSubmit: applyRange }, [
          field('Start (UTC)', input('datetime-local', form.from, value => { refresh.setMode('fixed'); form.from = value; }, { step: 1, required: true })),
          field('End (UTC)', input('datetime-local', form.to, value => { refresh.setMode('fixed'); form.to = value; }, { step: 1, required: true })),
          field('Bucket size', select(form.width, policy.tiers.map(tier => [String(tier.resolutionSeconds), resolutionName(tier.resolutionSeconds)]), value => { form.width = value; })),
          field('Protocol', select(form.protocol, Object.entries(metrics).map(([id, info]) => [id, info.label]), value => { form.protocol = value; })),
          field('Reporting node', select(form.reporter, nodes, value => { form.reporter = value; })),
          submit(trend.loading, 'Apply filters'),
        ]),
        errorMessage(invalid.value || trend.error),
        selection && ui('p', { class: 'observation' }, [time(selection.from), ' → ', time(selection.to),
          ' · ' + metric.label + ' · ' + (selection.reporter ? name(selection.reporter) : 'All reporting nodes')]),
        ui('p', { class: 'observation' }, metric.label + ' counts are reported by the ' + metric.reporter + '.'),
        result && timeline(points, result, metric.unit, selection.metric, name),
        result && routeSummary(points, name, metric.unit),
      ]);
    }

    function ingressPanel() {
      if (!config.value.trends) return null;
      const result = ingress.result;
      const buckets = result?.history.buckets ?? [];
      const gatewayIds = config.value.nodes.filter(node => node.gateway).map(node => node.nodeId);
      const current = reporterIds(buckets, gatewayIds, ingress.selection?.reporter, true);
      const selectable = reporterIds(buckets, gatewayIds, '', true);
      if (selectedGateway.value && !selectable.includes(selectedGateway.value)) selectable.push(selectedGateway.value);
      const groups = [...new Set(buckets.flatMap(bucket => bucket.sources.flatMap(row => row.counts.map(item => item.series.countryCode))))];
      if (country.value && !groups.includes(country.value)) groups.push(country.value);
      const points = bucketRows(buckets, current, country.value, result?.history.impacts);
      return ui('section', { class: 'data-panel history-panel', 'aria-labelledby': 'history-ingress-heading', 'aria-busy': ingress.loading }, [
        ui('h2', { id: 'history-ingress-heading' }, 'Gateway requests by country'),
        ui('div', { class: 'history-controls history-compact-controls' }, [
          field('Gateway', select(selectedGateway.value, [['', 'All Gateways'], ...selectable.map(id => [id, name(id)])], value => {
            selectedGateway.value = value;
            if (range) loadTrend(ingress, 'GATEWAY_REQUESTS', value);
          })),
          field('Country group', select(country.value, [['', 'All country groups'], ...groups.sort().map(code => [code, countryName(code)])], value => { country.value = value; })),
        ]),
        errorMessage(ingress.error),
        result && timeline(points, result, 'requests', 'HTTP', name),
      ]);
    }

    function uniquePanel() {
      const settings = config.value.uniqueIp;
      return ui('section', { class: 'data-panel history-panel', 'aria-labelledby': 'history-unique-heading', 'aria-busy': estimates.loading }, [
        ui('h2', { id: 'history-unique-heading' }, 'Unique source IP estimates'),
        settings ? [
          ui('form', { class: 'history-controls', onSubmit: applyIp }, [
            field('Calendar period', select(ip.grain, [['daily', 'Day'], ['monthly', 'Month']].filter(([grain]) => settings[grain + 'Enabled']), chooseGrain)),
            field((ip.grain === 'daily' ? 'Date' : 'Month') + ' (' + settings.timeZone + ')',
              input(ip.grain === 'daily' ? 'date' : 'month', ip.period, value => { ip.period = value; }, { required: true })),
            field('IP scope', select(ip.scope, [['', 'Cluster'], ...settings.gateways.map(gateway => [gateway.gatewayId,
              knownNodes.value.get(gateway.nodeId) || gateway.gatewayId])], value => { ip.scope = value; })),
            submit(estimates.loading, 'Check estimate'),
          ]),
          settings.dailyEnabled !== settings.monthlyEnabled && ui('p', { class: 'observation' },
            settings.dailyEnabled ? 'Monthly estimates are disabled.' : 'Daily estimates are disabled.'),
          errorMessage(estimates.error), estimates.result && ipEstimate(estimates.result),
        ] : ui('p', { class: 'data-empty' }, 'Daily and monthly unique IP estimates are disabled.'),
      ]);
    }

    return () => ui('div', { class: 'data-page traffic-page history-page' }, [
      actionBar(observation(config.value?.observedAt, 'Last observed'), [props.renderModes?.()]),
      errorMessage(failure.value),
      !config.value && !failure.value && ui('p', { class: 'data-empty', role: 'status' }, 'Loading history settings…'),
      config.value && [trendPanel(), ingressPanel(), uniquePanel()],
    ]);
  },
};
