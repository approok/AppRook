import assert from 'node:assert/strict';
import test from 'node:test';

import * as nodes from '../../../resources/com/approok/app/management-ui/node-presentation.js';

const now = 1_800_000_000_000;
const node = (nodeId, fields = {}) => ({ nodeId, name: nodeId, role: 'Worker', communication: 'connected', ...fields });
const health = (nodeId, fields = {}) => ({ nodeId, status: 'healthy', checkedAt: now + 1000, ...fields });
const listing = (rows, fields = {}) => ({ nodes: rows, observedAt: now - 5000, ...fields });
const healthReport = (rows, fields = {}) => ({ nodes: rows, observedAt: now + 1000, partial: false, ...fields });
const ids = rows => rows.map(row => row.nodeId);

function resources(jvm, measuredAt = now) {
  return { resources: { measuredAt, jvm, environment: { cpuPercent: 99, ramUsedBytes: 100, ramTotalBytes: 100 } } };
}

function joinedRows(rows, observations = rows.map(row => health(row.nodeId))) {
  return nodes.joinNodeObservations(listing(rows), healthReport(observations)).rows;
}

test('the membership source owns node identity and an equal-sized mismatched health report is partial', () => {
  const membership = listing([node('a', { name: 'Current name' }), node('b')], { links: [] });
  const result = nodes.joinNodeObservations(membership, healthReport([
    health('x'), health('a', { name: 'Stale name' }),
  ]));
  assert.deepEqual(ids(result.rows).sort(), ['a', 'b']);
  assert.equal(result.rows.find(row => row.nodeId === 'a').name, 'Current name');
  assert.equal(result.healthyCount, 1);
  assert.equal(result.totalCount, 2);
  assert.equal(result.partial, true);
});

test('coverage checks missing, extra and duplicate membership, explicit partial responses and retained observations', () => {
  const member = node('a');
  const members = listing([member]);
  const report = healthReport([health('a')]);
  const complete = nodes.joinNodeObservations(members, report);
  assert.equal(complete.partial, false);
  assert.equal(complete.healthyCount, 1);
  assert.equal(complete.totalCount, 1);

  for (const [membership, observation] of [
    [members, healthReport([])],
    [members, healthReport([health('a'), health('x')])],
    [listing([member, member]), report],
    [listing([member], { partial: true }), report],
    [members, healthReport([health('a')], { partial: true })],
    [{ ...members, previous: true }, report],
    [members, { ...report, previous: true }],
  ]) {
    const result = nodes.joinNodeObservations(membership, observation);
    assert.equal(result.partial, true);
    assert.equal(result.totalCount, 1);
    assert.deepEqual(ids(result.rows), ['a']);
    assert.equal(result.membershipObservedAt, members.observedAt);
    assert.equal(result.healthObservedAt, report.observedAt);
  }
});

test('an unavailable membership or health source leaves the ratio unknown and a complete empty response yields zero', () => {
  const membershipMissing = nodes.joinNodeObservations(null, healthReport([health('a')]));
  assert.deepEqual(membershipMissing.rows, []);
  assert.equal(membershipMissing.healthyCount, null);
  assert.equal(membershipMissing.totalCount, null);
  assert.equal(membershipMissing.partial, true);

  const healthMissing = nodes.joinNodeObservations(listing([node('a')]), null);
  assert.deepEqual(ids(healthMissing.rows), ['a']);
  assert.equal(healthMissing.healthyCount, null);
  assert.equal(healthMissing.totalCount, 1);
  assert.equal(healthMissing.partial, true);

  const empty = nodes.joinNodeObservations(listing([]), healthReport([]));
  assert.equal(empty.healthyCount, 0);
  assert.equal(empty.totalCount, 0);
  assert.equal(empty.partial, false);
});

test('attention order is shared and the overview selects the first six nodes', () => {
  const membership = [node('D'), node('B'), node('E'), node('G'), node('A', { communication: 'local' }),
    node('F', { communication: 'disconnected' }), node('C')];
  const observations = [health('D'), health('G', { status: 'unavailable' }), health('B'), health('A'),
    health('F'), health('C', { status: 'timeout' })];
  const result = nodes.joinNodeObservations(listing(membership), healthReport(observations));
  assert.equal(result.healthyCount, 3);
  const disconnected = result.rows.find(row => row.nodeId === 'F');
  assert.equal(disconnected.communication, 'disconnected');
  assert.equal(disconnected.healthStatus, 'healthy');

  assert.deepEqual(ids(nodes.selectAttentionNodes(result.rows)), ['F', 'G', 'C', 'E', 'A', 'B']);
  assert.deepEqual(ids(nodes.selectNodePage(result.rows, { sort: 'status' }).rows),
    ['F', 'G', 'C', 'E', 'A', 'B', 'D']);
});

test('missing, unchecked, checking and unknown health sort before verified health using name then ID', () => {
  const membership = [
    node('verified', { name: 'A verified' }),
    node('same-b', { name: 'Same display name' }),
    node('same-a', { name: 'Same display name' }),
    node('missing', { name: 'A missing' }),
    node('checking', { name: 'B checking' }),
    node('timeout', { name: 'Z timeout' }),
    node('disconnected', { name: 'Z disconnected', communication: 'disconnected' }),
  ];
  const observations = [
    health('verified'), health('same-b', { status: 'unchecked' }), health('same-a', { status: 'unrecognized' }),
    health('checking', { status: 'checking' }), health('timeout', { status: 'timeout' }),
    health('disconnected', { status: 'timeout' }),
  ];
  const rows = joinedRows(membership, observations);
  assert.deepEqual(ids(nodes.selectNodePage(rows, { sort: 'status' }).rows),
    ['disconnected', 'timeout', 'missing', 'checking', 'same-a', 'same-b', 'verified']);
});

test('node measurements use only JVM CPU and maximum heap, with independent measurement and health times', () => {
  const [measured] = joinedRows([node('a')], [
    health('a', { runtime: resources({ cpuPercent: 12.5, heapUsedBytes: 32, heapCommittedBytes: 64, heapMaxBytes: 128 }) }),
  ]);
  assert.equal(measured.cpuPercent, 12.5);
  assert.equal(measured.heapPercent, 25);
  assert.equal(measured.measuredAt, now);
  assert.equal(measured.checkedAt, now + 1000);

  const [zero] = joinedRows([node('a')], [
    health('a', { runtime: resources({ cpuPercent: 0, heapUsedBytes: 0, heapMaxBytes: 64 }) }),
  ]);
  assert.equal(zero.cpuPercent, 0);
  assert.equal(zero.heapPercent, 0);
});

test('missing and non-finite node measurements and non-positive heap limits remain unknown', () => {
  for (const jvm of [
    undefined, {},
    { cpuPercent: Infinity, heapUsedBytes: 32, heapMaxBytes: 0 },
    { cpuPercent: NaN, heapUsedBytes: 32, heapMaxBytes: -4 },
    { cpuPercent: null, heapUsedBytes: 32, heapMaxBytes: Infinity },
    { cpuPercent: null, heapUsedBytes: Infinity, heapMaxBytes: 64 },
    { cpuPercent: null, heapUsedBytes: null, heapMaxBytes: 64 },
  ]) {
    const [row] = joinedRows([node('a')], [health('a', { runtime: resources(jvm) })]);
    assert.equal(row.cpuPercent, null);
    assert.equal(row.heapPercent, null);
  }
});

test('unstamped JVM values can populate current cells without creating a series point', () => {
  const [row] = joinedRows([node('a')], [health('a', {
    runtime: resources({ cpuPercent: 27, heapUsedBytes: 32, heapMaxBytes: 128 }, null),
  })]);
  assert.equal(row.cpuPercent, 27);
  assert.equal(row.heapPercent, 25);
  assert.equal(row.measuredAt, null);
  const series = nodes.updateJvmSeries(new Map(), [row], { visibleNodeIds: ['a'] });
  assert.equal(series.has('a'), false);
});

test('JVM samples deduplicate by node and measured time, independent of health and list refreshes', () => {
  const observations = (measuredAt, checkedAt, cpuPercent) => ['a', 'b'].map(nodeId =>
    health(nodeId, { checkedAt, runtime: resources({ cpuPercent, heapUsedBytes: 32, heapMaxBytes: 128 }, measuredAt) }));
  const membership = [node('a'), node('b')];
  const visible = { visibleNodeIds: ['a', 'b'] };
  let series = nodes.updateJvmSeries(new Map(), joinedRows(membership, observations(now, now + 1000, 10)), visible);
  assert.deepEqual([...series.keys()].sort(), ['a', 'b']);
  series = nodes.updateJvmSeries(series, joinedRows(membership, observations(now, now + 2000, 44)), visible);
  series = nodes.updateJvmSeries(series, joinedRows(membership, observations(now - 1, now + 3000, 55)), visible);
  const sampleList = nodeId => series.get(nodeId).map(({ measuredAt, cpuPercent, heapPercent }) =>
    [measuredAt, cpuPercent, heapPercent]);
  assert.deepEqual(sampleList('a'), [[now, 10, 25]]);
  assert.deepEqual(sampleList('b'), [[now, 10, 25]]);
  series = nodes.updateJvmSeries(series, joinedRows(membership, observations(now + 4000, now + 5000, 0)), visible);
  assert.deepEqual(sampleList('a'), [[now, 10, 25], [now + 4000, 0, 25]]);
});

test('JVM series are held only for visible IDs and a selected node still in membership', () => {
  const membership = Array.from({ length: 26 }, (_, i) => node('n-' + i));
  const observations = membership.map(row => health(row.nodeId, {
    runtime: resources({ cpuPercent: 1, heapUsedBytes: 1, heapMaxBytes: 2 }),
  }));
  const rows = joinedRows(membership, observations);
  const visibleNodeIds = ids(rows.slice(0, 24));
  const first = nodes.updateJvmSeries(new Map(), rows, { visibleNodeIds, selectedNodeId: 'n-24' });
  assert.equal(first.size, 25);
  assert.equal(first.has('n-25'), false);

  const second = nodes.updateJvmSeries(first, rows.slice(0, 24), { visibleNodeIds: ['n-1'], selectedNodeId: 'n-24' });
  assert.deepEqual([...second.keys()], ['n-1']);
});

test('default grouping uses roles, substitutes Unspecified and applies attention within each group', () => {
  const rows = joinedRows([
    node('worker-healthy', { name: 'Alpha' }), node('role-empty', { role: '' }),
    node('worker-troubled', { name: 'Zulu' }), node('role-absent', { role: undefined }),
    node('gateway', { role: 'Gateway' }),
  ], [
    health('worker-healthy'), health('worker-troubled', { status: 'timeout' }), health('gateway'),
  ]);
  const groups = nodes.selectNodePage(rows, {}).groups;
  assert.deepEqual(groups.map(group => group.label).sort(), ['Gateway', 'Unspecified', 'Worker']);
  assert.deepEqual(ids(groups.find(group => group.label === 'Worker').rows), ['worker-troubled', 'worker-healthy']);
  assert.deepEqual(ids(groups.find(group => group.label === 'Unspecified').rows).sort(), ['role-absent', 'role-empty']);
});

test('name and JVM CPU sorts order all roles together, break ties by ID and put missing CPU last', () => {
  const membership = [
    node('low', { name: 'Alpha' }), node('high-b', { role: 'Gateway', name: 'Bravo' }),
    node('none', { role: 'Gateway', name: 'Able' }), node('high-a', { name: 'Bravo' }),
  ];
  const observations = [
    health('low', { runtime: resources({ cpuPercent: 0 }) }),
    health('high-a', { runtime: resources({ cpuPercent: 8 }) }),
    health('high-b', { runtime: resources({ cpuPercent: 8 }) }),
    health('none'),
  ];
  const rows = joinedRows(membership, observations);
  assert.deepEqual(ids(nodes.selectNodePage(rows, { sort: 'name' }).rows), ['none', 'low', 'high-a', 'high-b']);
  assert.deepEqual(ids(nodes.selectNodePage(rows, { sort: 'metric' }).rows), ['high-a', 'high-b', 'low', 'none']);
});

test('text, application type and connection constrain the health counts before the health filter', () => {
  const membership = [
    node('keep-healthy', { name: 'East healthy' }),
    node('keep-timeout', { name: 'East timeout' }),
    node('wrong-type', { name: 'East gateway', role: 'Gateway' }),
    node('wrong-connection', { name: 'East disconnected', communication: 'disconnected' }),
    node('wrong-text', { name: 'West healthy' }),
  ];
  const observations = membership.map(row => health(row.nodeId, row.nodeId === 'keep-timeout' ? { status: 'timeout' } : {}));
  const rows = joinedRows(membership, observations);
  const result = nodes.selectNodePage(rows, { query: 'east', type: 'Worker', connection: 'connected', health: 'attention' });
  assert.equal(result.healthCounts.all, 2);
  assert.equal(result.healthCounts.healthy, 1);
  assert.equal(result.healthCounts.attention, 1);
  assert.deepEqual(ids(result.rows), ['keep-timeout']);
});

test('paging handles zero, one, 24 and 25 nodes, and repeats a split role header', () => {
  const membership = Array.from({ length: 25 }, (_, i) => node('worker-' + String(i + 1).padStart(2, '0')));
  const rows = joinedRows(membership);
  for (const [count, pageCount, visible] of [[0, 1, 0], [1, 1, 1], [24, 1, 24], [25, 2, 24]]) {
    const result = nodes.selectNodePage(rows.slice(0, count), { page: 1 });
    assert.equal(result.page, 1);
    assert.equal(result.pageCount, pageCount);
    assert.equal(result.healthCounts.all, count);
    assert.equal(result.rows.length, visible);
  }
  const second = nodes.selectNodePage(rows, { page: 2 });
  assert.deepEqual(ids(second.rows), ['worker-25']);
  assert.deepEqual(second.groups.map(group => group.label), ['Worker']);
  const clamped = nodes.selectNodePage(rows, { page: 99 });
  assert.equal(clamped.page, 2);
  assert.equal(nodes.selectNodePage(rows, { page: 0 }).page, 1);
});

test('restoring a matching node takes its current page and a lost selection clamps to the last valid page', () => {
  const membership = Array.from({ length: 25 }, (_, i) => node('worker-' + String(i + 1).padStart(2, '0')));
  const rows = joinedRows(membership);
  const restored = nodes.selectNodePage(rows, { page: 1, restoreNodeId: 'worker-25' });
  assert.equal(restored.page, 2);
  assert.equal(restored.selectedNodeId, 'worker-25');
  assert.deepEqual(ids(restored.rows), ['worker-25']);

  const lost = nodes.selectNodePage(rows.slice(0, 24), { page: 2, restoreNodeId: 'worker-25' });
  assert.equal(lost.page, 1);
  assert.equal(lost.selectedNodeId, null);
  assert.equal(lost.rows.length, 24);
});
