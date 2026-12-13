import { onChangeOf, ui } from './management-dom.js';
import { measurement } from './management-view.js';

// Repaint the current sample set without restarting the view's refresh cycle.
export function observeChart(canvas, draw) {
  onChangeOf(canvas, (element, _, onCleanup) => {
    if (!element) return;
    const observer = new ResizeObserver(draw);
    observer.observe(element);
    window.addEventListener('managementthemechange', draw);
    onCleanup(() => {
      observer.disconnect();
      window.removeEventListener('managementthemechange', draw);
    });
  }, { flush: 'post' });
}

export function chartPalette(element) {
  const style = getComputedStyle(element);
  const color = name => style.getPropertyValue(name).trim();
  return {
    font: '11px ' + style.fontFamily,
    text: color('--muted'),
    grid: color('--line'),
    missing: color('--chart-missing'),
    partial: color('--chart-partial'),
    traffic: color('--traffic-series') || color('--series-1'),
    color,
  };
}

const validCount = value => Number.isSafeInteger(value) && value >= 0;
const positive = value => Number.isFinite(value) && value > 0;
const sum = values => values.reduce((total, value) => total + value, 0);

export function summarizeInventoryCount(rows, partial = false) {
  const coverage = !Array.isArray(rows) || partial;
  return { count: coverage && !rows?.length ? null : rows.length, partial: coverage };
}

function listening(response, kind, field, valid) {
  const servers = (response?.servers ?? []).filter(row => row.kind === kind && row.state === 'listening');
  const values = servers.map(row => row[field]).filter(valid);
  const partial = !response?.servers || !!response.partial || values.length !== servers.length;
  return { servers, total: partial && !values.length ? null : sum(values), partial };
}

export function summarizeGatewayRequests(response) {
  const { servers, total, partial } = listening(response, 'gateway', 'requestsPerSecond',
    value => Number.isFinite(value) && value >= 0);
  const seconds = servers[0]?.rateWindowSeconds;
  const shared = positive(seconds) && servers.every(row =>
    row.rateWindowSeconds === seconds && validCount(row.requestsInWindow));
  return {
    requestsPerSecond: total,
    requestsInWindow: shared ? sum(servers.map(row => row.requestsInWindow)) : null,
    rateWindowSeconds: shared ? seconds : null, partial,
  };
}

export function summarizeTcpConnections(response) {
  const { total, partial } = listening(response, 'application', 'activeConnections', validCount);
  return { activeConnections: total, partial };
}

const sameLoad = (a, b) => a.waiting === b.waiting && a.running === b.running;

function latestLoad(readings) {
  if (!readings.every(row => positive(row.observedAt))) return null;
  const latest = readings.reduce((a, b) => a.observedAt > b.observedAt ? a : b);
  return readings.every(row => row.observedAt < latest.observedAt || sameLoad(row, latest)) ? latest : null;
}

export function summarizeQueueWork(response) {
  const stores = new Map();
  let partial = !response?.queues || !!response.partial;
  for (const row of response?.queues ?? []) {
    if (row.kind !== 'QueueWorker') continue;
    const { mode, backingCacheName, depthSourceNodeId } = row;
    if (!['LOCAL', 'REPLICATED', 'PARTITIONED'].includes(mode) ||
        ![backingCacheName, depthSourceNodeId].every(id => typeof id === 'string' && id.trim())) {
      partial = true;
      continue;
    }
    // Distributed stores may report the same work from different replicas.
    const key = JSON.stringify([mode, backingCacheName]);
    if (!stores.has(key)) stores.set(key, new Map());
    const sources = stores.get(key);
    if (!sources.has(depthSourceNodeId)) sources.set(depthSourceNodeId, []);
    if (row.loadStatus !== 'ok' || !validCount(row.waiting) || !validCount(row.running)) {
      partial = true;
      continue;
    }
    sources.get(depthSourceNodeId).push(row);
  }
  let waiting = 0;
  let running = 0;
  let observed = false;
  for (const sources of stores.values()) {
    for (const readings of sources.values()) {
      if (!readings.length) continue;
      let pair = readings[0];
      if (pair.mode !== 'LOCAL' && sources.size > 1) {
        partial = true;
        break;
      }
      if (!readings.every(row => sameLoad(row, pair))) {
        partial = true;
        pair = latestLoad(readings);
      }
      if (!pair) continue;
      waiting += pair.waiting;
      running += pair.running;
      observed = true;
    }
  }
  return partial && !observed ? { waiting: null, running: null, partial } : { waiting, running, partial };
}

function trafficScale(protocol) {
  return protocol === 'TCP' ? 1024 : 1;
}

export function summarizeTraffic(snapshot, protocol) {
  const links = (snapshot?.links ?? []).filter(link => link.protocol === protocol);
  const measured = links.filter(link => Number.isFinite(link.ratePerMinute) && link.ratePerMinute >= 0);
  const partial = !snapshot?.links || !!snapshot.partial || measured.length !== links.length;
  const windows = new Set(measured.map(link => link.windowSeconds));
  if (!measured.length || positive(snapshot?.windowSeconds)) windows.add(snapshot?.windowSeconds);
  let windowStatus = 'shared';
  if (![...windows].every(positive)) windowStatus = 'unavailable';
  else if (windows.size > 1) windowStatus = 'mixed';
  else if (snapshot?.mixedWindows) windowStatus = positive(snapshot.windowSeconds) ? 'mixed-sampling' : 'mixed';
  const windowSeconds = windowStatus === 'shared' ? [...windows][0] : null;
  const rates = measured.map(link => ({ ...link, rate: link.ratePerMinute / 60 / trafficScale(protocol) }));
  const totalRate = windowSeconds && (rates.length || !partial) ? sum(rates.map(link => link.rate)) : null;
  const routes = rates.filter(link => link.rate > 0).sort((a, b) => b.rate - a.rate ||
    a.fromNodeId.localeCompare(b.fromNodeId) || a.toNodeId.localeCompare(b.toNodeId)).slice(0, 3);
  return { totalRate, windowStatus, windowSeconds, partial, routes };
}

export function trafficHistoryQueryLimit({ retentionSeconds, resolutionSeconds, maxQueryBuckets }) {
  if (![retentionSeconds, resolutionSeconds, maxQueryBuckets].every(positive)) return 0;
  return Math.floor(Math.min(12, maxQueryBuckets, retentionSeconds / resolutionSeconds));
}

export function mergeTrafficHistory(previous, { protocol, resolutionSeconds, rows, impacts = [], impactTrackingLimited }) {
  const index = point => JSON.stringify([point.protocol, point.resolutionSeconds, point.startMs]);
  const points = new Map(previous.map(point => [index(point), point]));
  for (const row of rows) {
    const { startMs, endMs } = row;
    const total = Number.isFinite(row.total) ? row.total / trafficScale(protocol) : null;
    // Impacts can outlive their reporting node's membership.
    const affected = impacts.some(impact => impact.fromMs < endMs && impact.toMs > startMs);
    const point = {
      protocol, resolutionSeconds, startMs, endMs, total,
      rate: total == null || endMs <= startMs ? null : total * 1000 / (endMs - startMs),
      partial: affected || !!row.impacted || !!row.partial, provisional: row.finalized === false,
    };
    points.set(index(point), point);
  }
  return { points: [...points.values()].sort((a, b) => a.startMs - b.startMs), impactTrackingLimited: !!impactTrackingLimited };
}

export function appendSample(points, sample, key) {
  const time = sample[key];
  if (!positive(time) || time <= points.at(-1)?.[key]) return points;
  return [...points.slice(-89).filter(point => point[key] >= time - 30 * 60_000), sample];
}

export function recordMetricSample(points, { value, observedAt, partial = false, previous, gap = false }, receivedAt) {
  if (previous) return points;
  const measured = positive(observedAt);
  return appendSample(points, {
    timeMs: measured ? observedAt : receivedAt, timeSource: measured ? 'observed' : 'received',
    value: !partial && Number.isFinite(value) ? value : null, partial, gap,
  }, 'timeMs');
}

const clock = new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' });

function sampleLabel(point, unit) {
  return [
    clock.format(point.timeMs) + (point.endMs ? ' – ' + clock.format(point.endMs) : ''),
    point.timeSource === 'received' && 'Received',
    measurement(point.value, unit), point.partial && 'Partial', point.provisional && 'Provisional',
  ].filter(Boolean).join(' · ');
}

export function sampleDetails(label, points, unit) {
  if (!points.length) return null;
  const range = clock.format(points[0].timeMs) + (points.length > 1 || points[0].endMs
    ? ' – ' + clock.format(points.at(-1).endMs ?? points.at(-1).timeMs) : '');
  return ui('details', { class: 'sample-details' }, [
    ui('summary', { 'aria-label': label + ' samples, ' + range }, range),
    ui('ol', { tabindex: 0, 'aria-label': label }, points.map(point =>
      ui('li', { key: point.timeMs }, sampleLabel(point, unit)))),
  ]);
}

// Use timestamps for spacing and start a new stroke after every gap.
export function samplePlot(points, { label, unit, bars = false, ceiling, compact = false }) {
  if (!points.length) return null;
  const width = compact ? 144 : 560;
  const height = compact ? 38 : 118;
  const bottom = height - 4;
  const start = points[0].timeMs;
  const end = points.at(-1).endMs ?? points.at(-1).timeMs;
  const x = time => 4 + (width - 8) * (end === start ? .5 : (time - start) / (end - start));
  const maximum = ceiling || Math.max(...points.map(p => p.value ?? 0)) || 1;
  const marks = [];
  let stroke = '';
  let fill = '';
  let previous;
  for (const point of points) {
    if (!Number.isFinite(point.value)) {
      previous = null;
      continue;
    }
    const left = x(point.timeMs);
    const right = point.endMs ? x(point.endMs) : left;
    const px = (left + right) / 2;
    const py = bottom - (bottom - 4) * point.value / maximum;
    const attrs = { key: point.timeMs, class: ['sample-mark', { partial: point.partial, provisional: point.provisional }] };
    const title = ui('title', sampleLabel(point, unit));
    if (bars) {
      const size = (right - left) * .65;
      marks.push(ui('rect', { ...attrs, x: px - size / 2, y: py, width: size, height: Math.max(1, bottom - py) }, title));
    } else {
      if (previous && !point.gap && !point.partial && (!previous.endMs || previous.endMs === point.timeMs)) {
        const line = 'M' + previous.x + ' ' + previous.y + 'L' + px + ' ' + py;
        stroke += line;
        fill += line + 'V' + bottom + 'H' + previous.x + 'Z';
      }
      previous = point.partial ? null : { x: px, y: py, endMs: point.endMs };
      marks.push(ui('circle', { ...attrs, cx: px, cy: py, r: compact && points.length > 8 ? 1.4 : 3 }, title));
    }
  }
  return ui('svg', {
    class: ['sample-plot', { compact }], role: 'img', viewBox: '0 0 ' + width + ' ' + height,
    preserveAspectRatio: 'none', 'aria-label': label + ' · ' + unit.trim() + '. Gaps indicate missing or partial observations.',
  }, [
    !compact && ui('path', { class: 'overview-grid', d: 'M0 4H560 M0 59H560 M0 114H560' }),
    fill && ui('path', { class: 'sample-fill', d: fill }),
    stroke && ui('path', { class: 'sample-line', d: stroke }),
    ...marks,
  ]);
}
