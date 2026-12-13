import assert from 'node:assert/strict';
import test from 'node:test';

import * as metrics from '../../../resources/com/approok/app/management-ui/management-metrics.js';

const now = 1_800_000_000_000;

const gateway = (fields = {}) => ({
  kind: 'gateway', state: 'listening', requestsPerSecond: 2, requestsInWindow: 120, rateWindowSeconds: 60,
  ...fields
});

const listener = (fields = {}) => ({ kind: 'application', state: 'listening', activeConnections: 3, ...fields });

const worker = (fields = {}) => ({
  kind: 'QueueWorker', mode: 'LOCAL', backingCacheName: 'work', depthSourceNodeId: 'node-a',
  loadStatus: 'ok', observedAt: now, waiting: 1, running: 1, ...fields
});

const route = (fields = {}) => ({
  fromNodeId: 'a', toNodeId: 'b', protocol: 'HTTP', ratePerMinute: 120, windowSeconds: 60, ...fields
});

function snapshot(links, fields = {}) {
  return { capturedAt: now, partial: false, mixedWindows: false, windowSeconds: 60, links, ...fields };
}

function trafficRow(startMs, total, fields = {}) {
  return { startMs, endMs: startMs + 5000, total, finalized: true, partial: false, ...fields };
}

function historyObservation(rows, fields = {}) {
  return { protocol: 'HTTP', resolutionSeconds: 5, rows, impactTrackingLimited: false, ...fields };
}

test('gateway totals only include listening gateways with a shared count window', () => {
  const servers = [
    gateway(),
    gateway({ requestsPerSecond: 0.5, requestsInWindow: 30 }),
    gateway({ kind: 'application', requestsPerSecond: 100, requestsInWindow: 6000 }),
    gateway({ state: 'closed', requestsPerSecond: 100, requestsInWindow: 6000 }),
  ];
  assert.deepEqual(metrics.summarizeGatewayRequests({ servers }), {
    requestsPerSecond: 2.5, requestsInWindow: 150, rateWindowSeconds: 60, partial: false,
  });
});

test('gateway rates remain available when counts cannot share a window', () => {
  for (const second of [
    gateway({ rateWindowSeconds: 120, requestsInWindow: 240 }),
    gateway({ rateWindowSeconds: undefined }),
    gateway({ rateWindowSeconds: 0 }),
    gateway({ requestsInWindow: null }),
  ]) {
    const result = metrics.summarizeGatewayRequests({ servers: [gateway(), second] });
    assert.equal(result.requestsPerSecond, 4);
    assert.equal(result.requestsInWindow, null);
    assert.equal(result.rateWindowSeconds, null);
  }
});

test('gateway coverage distinguishes a reported zero, a subtotal and absent observations', () => {
  assert.deepEqual(metrics.summarizeGatewayRequests({
    servers: [gateway({ requestsPerSecond: 0, requestsInWindow: 0 })],
  }), { requestsPerSecond: 0, requestsInWindow: 0, rateWindowSeconds: 60, partial: false });

  const subtotal = metrics.summarizeGatewayRequests({
    servers: [gateway(), gateway({ requestsPerSecond: undefined, requestsInWindow: undefined })],
  });
  assert.equal(subtotal.requestsPerSecond, 2);
  assert.equal(subtotal.partial, true);

  for (const response of [null, { partial: true, servers: [] }]) {
    const result = metrics.summarizeGatewayRequests(response);
    assert.equal(result.requestsPerSecond, null);
    assert.equal(result.requestsInWindow, null);
    assert.equal(result.partial, true);
  }
});

test('TCP counts only listening application connections and ignores lifetime and cluster counters', () => {
  assert.deepEqual(metrics.summarizeTcpConnections({ servers: [
    listener({ activeConnections: 4, openedConnections: 400 }),
    listener({ activeConnections: 0 }),
    listener({ activeConnections: 7 }),
    listener({ kind: 'cluster_communication', activeConnections: 100 }),
    listener({ state: 'closed', activeConnections: 100 }),
  ] }), { activeConnections: 11, partial: false });
});

test('TCP and inventory counts distinguish complete zero from partial and missing coverage', () => {
  assert.deepEqual(metrics.summarizeTcpConnections({ servers: [listener({ activeConnections: 0 })] }),
    { activeConnections: 0, partial: false });
  assert.deepEqual(metrics.summarizeTcpConnections({
    servers: [listener(), listener({ activeConnections: null })],
  }), { activeConnections: 3, partial: true });
  assert.deepEqual(metrics.summarizeTcpConnections({ partial: true, servers: [] }),
    { activeConnections: null, partial: true });
  assert.deepEqual(metrics.summarizeInventoryCount([{ name: 'cache-a' }, { name: 'cache-b' }]),
    { count: 2, partial: false });
  assert.deepEqual(metrics.summarizeInventoryCount([{ topic: 'observed' }], true), { count: 1, partial: true });
  assert.deepEqual(metrics.summarizeInventoryCount([]), { count: 0, partial: false });
  assert.deepEqual(metrics.summarizeInventoryCount([], true), { count: null, partial: true });
  assert.deepEqual(metrics.summarizeInventoryCount(undefined), { count: null, partial: true });
});

test('shared worker observations count once and QueueCache rows are excluded', () => {
  for (const mode of ['LOCAL', 'REPLICATED', 'PARTITIONED']) {
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [
      worker({ id: 'worker-a', mode }),
      worker({ id: 'worker-b', mode }),
      worker({ kind: 'QueueCache', mode, waiting: 99, running: 99 }),
    ] }), { waiting: 1, running: 1, partial: false }, mode);
  }
});

test('same-named local stores on different nodes count independently', () => {
  assert.deepEqual(metrics.summarizeQueueWork({ queues: [worker(), worker({ depthSourceNodeId: 'node-b' })] }),
    { waiting: 2, running: 2, partial: false });
});

test('the newest conflicting worker observation supplies both counts regardless of row order', () => {
  const older = worker({ observedAt: now - 5000 });
  const newest = worker({ waiting: 3, running: 2 });
  for (const queues of [[older, newest], [newest, older]]) {
    assert.deepEqual(metrics.summarizeQueueWork({ queues }), { waiting: 3, running: 2, partial: true });
  }
  assert.deepEqual(metrics.summarizeQueueWork({
    queues: [worker({ observedAt: now - 5000, waiting: 10, running: 0 }), worker({ waiting: 0, running: 3 })],
  }), { waiting: 0, running: 3, partial: true });
});

test('conflicting equal or missing worker timestamps omit the ambiguous pair', () => {
  const trusted = worker({ backingCacheName: 'independent', waiting: 2, running: 0 });
  for (const conflict of [worker({ waiting: 3 }), worker({ waiting: 3, observedAt: undefined })]) {
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [worker(), conflict, trusted] }),
      { waiting: 2, running: 0, partial: true });
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [worker(), conflict] }),
      { waiting: null, running: null, partial: true });
  }
  assert.deepEqual(metrics.summarizeQueueWork({ queues: [
    worker({ observedAt: undefined }), worker({ observedAt: undefined }),
  ] }), { waiting: 1, running: 1, partial: false });
});

test('invalid identities, modes, load status and either count exclude the whole worker pair', () => {
  const invalid = [
    { backingCacheName: '' }, { depthSourceNodeId: undefined }, { mode: 'UNKNOWN' },
    { loadStatus: 'unavailable' }, { waiting: -1 }, { running: undefined }, { waiting: null },
    { running: Infinity }, { running: NaN }, { waiting: '2' },
  ];
  for (const fields of invalid) {
    const unavailable = worker(fields);
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [unavailable] }),
      { waiting: null, running: null, partial: true });
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [unavailable, worker({ backingCacheName: 'valid' })] }),
      { waiting: 1, running: 1, partial: true });
  }
});

test('ambiguous distributed copies are omitted without suppressing reliable local and other-mode groups', () => {
  for (const mode of ['REPLICATED', 'PARTITIONED']) {
    const copies = [worker({ mode }), worker({ mode, depthSourceNodeId: 'node-b' })];
    assert.deepEqual(metrics.summarizeQueueWork({ queues: copies }), { waiting: null, running: null, partial: true });
    assert.deepEqual(metrics.summarizeQueueWork({ queues: [...copies, worker({ waiting: 3, running: 0 })] }),
      { waiting: 3, running: 0, partial: true });
  }
  assert.deepEqual(metrics.summarizeQueueWork({ queues: [worker({ mode: 'REPLICATED' }), worker({ mode: 'PARTITIONED' })] }),
    { waiting: 2, running: 2, partial: false });
});

test('only complete empty queue observations produce zero without any worker reading', () => {
  assert.deepEqual(metrics.summarizeQueueWork({ queues: [] }), { waiting: 0, running: 0, partial: false });
  assert.deepEqual(metrics.summarizeQueueWork({ queues: [worker({ waiting: 0, running: 0 })] }),
    { waiting: 0, running: 0, partial: false });
  assert.deepEqual(metrics.summarizeQueueWork({ partial: true, queues: [] }),
    { waiting: null, running: null, partial: true });
  assert.deepEqual(metrics.summarizeQueueWork({ partial: true, queues: [worker()] }),
    { waiting: 1, running: 1, partial: true });
});

test('mixed traffic windows display each route in its own window and suppress the protocol total', () => {
  const response = snapshot([
    route({ fromNodeId: 'source-120', ratePerMinute: 120, windowSeconds: 120 }),
    route({ fromNodeId: 'source-300', ratePerMinute: 180, windowSeconds: 300 }),
  ], { mixedWindows: true, windowSeconds: null });
  for (const snapshotResponse of [response, { ...response, mixedWindows: false }]) {
    const summary = metrics.summarizeTraffic(snapshotResponse, 'HTTP');
    assert.equal(summary.partial, false);
    assert.equal(summary.totalRate, null);
    assert.equal(summary.windowSeconds, null);
    assert.equal(summary.windowStatus, 'mixed');
    assert.deepEqual(summary.routes.map(({ fromNodeId, rate, windowSeconds }) => [fromNodeId, rate, windowSeconds]),
      [['source-300', 3, 300], ['source-120', 2, 120]]);
  }
});

test('an unverified window suppresses the total without discarding the per-route rate', () => {
  const summary = metrics.summarizeTraffic(snapshot([
    route(), route({ toNodeId: 'missing-window', ratePerMinute: 180, windowSeconds: null }),
  ]), 'HTTP');
  assert.equal(summary.windowStatus, 'unavailable');
  assert.equal(summary.windowSeconds, null);
  assert.equal(summary.totalRate, null);
  assert.equal(summary.routes[0].rate, 3);
  assert.equal(summary.routes[0].windowSeconds, null);
});

test('a shared window sums all routes for the selected protocol and ranks the three busiest before rounding', () => {
  const summary = metrics.summarizeTraffic(snapshot([
    route({ fromNodeId: 'z', toNodeId: 'a', ratePerMinute: 123 }),
    route({ fromNodeId: 'a', toNodeId: 'd' }),
    route({ fromNodeId: 'b', toNodeId: 'b' }),
    route({ fromNodeId: 'a', toNodeId: 'c' }),
    route({ fromNodeId: '0', ratePerMinute: 0 }),
    route({ protocol: 'TCP', ratePerMinute: 61440 }),
  ]), 'HTTP');
  assert.equal(summary.windowStatus, 'shared');
  assert.equal(summary.windowSeconds, 60);
  assert.ok(Math.abs(summary.totalRate - 8.05) < 1e-12);
  assert.deepEqual(summary.routes.map(({ fromNodeId, toNodeId, rate }) => [fromNodeId, toNodeId, rate]),
    [['z', 'a', 2.05], ['a', 'c', 2], ['a', 'd', 2]]);
});

test('traffic uses KiB per second for TCP and messages per second for EventBus', () => {
  const response = snapshot([
    route({ protocol: 'TCP', ratePerMinute: 61440 }),
    route({ protocol: 'EVENTBUS', ratePerMinute: 150 }),
  ]);
  for (const [protocol, rate] of [['TCP', 1], ['EVENTBUS', 2.5]]) {
    const summary = metrics.summarizeTraffic(response, protocol);
    assert.equal(summary.totalRate, rate);
    assert.equal(summary.routes[0].rate, rate);
  }
});

test('traffic retains a partial observed subtotal and never infers zero from no observations', () => {
  const partial = metrics.summarizeTraffic(snapshot([route()], { partial: true }), 'HTTP');
  assert.equal(partial.partial, true);
  assert.equal(partial.totalRate, 2);
  const unobserved = metrics.summarizeTraffic(snapshot([], { partial: true }), 'HTTP');
  assert.equal(unobserved.partial, true);
  assert.equal(unobserved.totalRate, null);
  const zero = metrics.summarizeTraffic(snapshot([route({ ratePerMinute: 0 })]), 'HTTP');
  assert.equal(zero.totalRate, 0);
  assert.deepEqual(zero.routes, []);
});

test('traffic history separates missing and zero bins and computes rates from interval duration', () => {
  const { points } = metrics.mergeTrafficHistory([], historyObservation([
    trafficRow(now, 15),
    trafficRow(now + 5000, null),
    trafficRow(now + 10000, 0),
  ]));
  assert.deepEqual(points.map(({ startMs, endMs, total, rate }) => [startMs, endMs, total, rate]), [
    [now, now + 5000, 15, 3],
    [now + 5000, now + 10000, null, null],
    [now + 10000, now + 15000, 0, 0],
  ]);
  const tcp = metrics.mergeTrafficHistory([], historyObservation([
    trafficRow(now, 5120),
  ], { protocol: 'TCP' })).points[0];
  assert.equal(tcp.total, 5);
  assert.equal(tcp.rate, 1);
});

test('impacted intervals remain partial even with complete reporters and limited impact tracking is exposed', () => {
  const result = metrics.mergeTrafficHistory([], historyObservation([
    trafficRow(now, 3, { finalized: false, impacted: true }),
    trafficRow(now + 5000, 5, { partial: true }),
    trafficRow(now + 10000, 8),
  ], { impactTrackingLimited: true }));
  assert.equal(result.impactTrackingLimited, true);
  assert.deepEqual(result.points.map(({ partial, provisional }) => [partial, provisional]),
    [[true, true], [true, false], [false, false]]);
});

test('a finalized traffic point replaces its provisional value only within the same protocol and resolution', () => {
  let result = metrics.mergeTrafficHistory([], historyObservation([trafficRow(now, 3, { finalized: false })]));
  result = metrics.mergeTrafficHistory(result.points, historyObservation([trafficRow(now, 10)], { protocol: 'EVENTBUS' }));
  result = metrics.mergeTrafficHistory(result.points, historyObservation([
    trafficRow(now, 11, { endMs: now + 10000 }),
  ], { resolutionSeconds: 10 }));
  result = metrics.mergeTrafficHistory(result.points, historyObservation([trafficRow(now, 5)]));
  const point = (protocol, resolution) => result.points.find(entry =>
    entry.protocol === protocol && entry.resolutionSeconds === resolution && entry.startMs === now);
  assert.equal(result.points.length, 3);
  assert.equal(point('HTTP', 5).total, 5);
  assert.equal(point('HTTP', 5).provisional, false);
  assert.equal(point('HTTP', 10).total, 11);
  assert.equal(point('EVENTBUS', 5).total, 10);
});

test('traffic query size respects the display, server and retention limits', () => {
  for (const [retentionSeconds, resolutionSeconds, maxQueryBuckets, expected] of [
    [3600, 5, 180, 12],
    [3600, 5, 9, 9],
    [29, 5, 180, 5],
    [29, 30, 180, 0],
  ]) {
    assert.equal(metrics.trafficHistoryQueryLimit({ retentionSeconds, resolutionSeconds, maxQueryBuckets }), expected);
  }
});

test('sampling distinguishes measured zero, gaps, partial observations and receipt time', () => {
  let points = metrics.recordMetricSample([], { value: 0, observedAt: now }, now + 1);
  points = metrics.recordMetricSample(points, { observedAt: now + 20000 }, now + 20001);
  points = metrics.recordMetricSample(points, { value: 5, observedAt: now + 40000, partial: true }, now + 40001);
  points = metrics.recordMetricSample(points, { value: 4 }, now + 60000);
  assert.deepEqual(points.map(({ timeMs, timeSource, value, partial }) => [timeMs, timeSource, value, partial]), [
    [now, 'observed', 0, false],
    [now + 20000, 'observed', null, false],
    [now + 40000, 'observed', null, true],
    [now + 60000, 'received', 4, false],
  ]);
});

test('sampling does not append duplicate times, delayed readings or a previous result', () => {
  const points = metrics.recordMetricSample([], { value: 3, observedAt: now }, now + 1);
  for (const observation of [
    { value: 4, observedAt: now },
    { value: 2, observedAt: now - 5000 },
    { value: 3, observedAt: now + 5000, previous: true },
  ]) {
    assert.deepEqual(metrics.recordMetricSample(points, observation, now + 10000), points);
  }
  assert.equal(points.length, 1);
});

test('sampling keeps at most the 90 newest points within the last 30 minutes', () => {
  let points = [];
  for (let i = 0; i < 95; i++) {
    points = metrics.recordMetricSample(points, { value: i, observedAt: now + i * 5000 }, now + i * 5000);
  }
  assert.equal(points.length, 90);
  assert.equal(points[0].value, 5);
  assert.equal(points.at(-1).value, 94);

  const thirtyMinutes = 30 * 60 * 1000;
  let sparse = metrics.recordMetricSample([], { value: 1, observedAt: now - 1 }, now - 1);
  sparse = metrics.recordMetricSample(sparse, { value: 2, observedAt: now }, now);
  sparse = metrics.recordMetricSample(sparse, { value: 3, observedAt: now + thirtyMinutes }, now + thirtyMinutes);
  assert.deepEqual(sparse.map(point => point.value), [2, 3]);
});

test('a departed reporter budget impact marks only its interval partial and retains current reports', () => {
  const reporterIds = ['reporter-a'];
  const impacts = [{ fromMs: now, toMs: now + 5000, nodeId: 'departed-b', reason: 'budget' }];
  const report = historyObservation([
    trafficRow(now, 15, { reporterIds }),
    trafficRow(now + 5000, 20, { reporterIds }),
  ], { reporterIds, impacts });
  const result = metrics.mergeTrafficHistory([], report);
  assert.deepEqual(result.points.map(({ total, rate, partial }) => [total, rate, partial]), [
    [15, 3, true],
    [20, 4, false],
  ]);

  const noReport = metrics.mergeTrafficHistory([], historyObservation([
    trafficRow(now, null, { reporterIds: [] }),
  ], { reporterIds, impacts }));
  assert.deepEqual(noReport.points.map(({ total, rate, partial }) => [total, rate, partial]), [[null, null, true]]);
});

test('equal route windows with different sampling intervals suppress the aggregate and identify the sampling mismatch', () => {
  const response = snapshot([
    route({ fromNodeId: 'fast-sample', windowSeconds: 120, bucketSeconds: 5, ratePerMinute: 120 }),
    route({ fromNodeId: 'slow-sample', windowSeconds: 120, bucketSeconds: 10, ratePerMinute: 180 }),
  ], { mixedWindows: true, windowSeconds: 120, bucketSeconds: null });
  const summary = metrics.summarizeTraffic(response, 'HTTP');
  assert.equal(summary.totalRate, null);
  assert.equal(summary.windowStatus, 'mixed-sampling');
  assert.equal(summary.partial, false);
  assert.deepEqual(summary.routes.map(({ fromNodeId, rate, windowSeconds }) => [fromNodeId, rate, windowSeconds]),
    [['slow-sample', 3, 120], ['fast-sample', 2, 120]]);
});
