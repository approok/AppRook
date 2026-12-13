import { afterUpdate, cell, onChangeOf, ui, whenMounted, whenRemoved } from './management-dom.js';
import { appendSample, sampleDetails, samplePlot } from './management-metrics.js';
import { measurement, nodeHref, properties, stateBadge, timestamp } from './management-view.js';

// Each history series shares its CSS color with the corresponding metric key.
export const resourceMetrics = {
  JVM_CPU: ['Process CPU', '%', '--series-1'],
  HEAP_USED: ['Heap used', 'B', '--series-1'],
  HEAP_COMMITTED: ['Heap committed', 'B', '--series-2'],
  HEAP_MAX: ['Heap max', 'B', '--series-3'],
  ENV_CPU: ['Environment CPU', '%', '--series-1'],
  RAM_USED: ['RAM used', 'B', '--series-1'],
  RAM_TOTAL: ['RAM total', 'B', '--series-2'],
  GC_COUNT: ['GC pauses', 'count', '--series-1'],
  GC_TOTAL: ['Total pause time', 'ms', '--series-1'],
  GC_LONGEST: ['Longest pause', 'ms', '--series-2'],
};

const order = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
const pageSize = 24;
const states = new Map([
  ['local', ['Local', 'local']],
  ['connected', ['Connected', 'good']],
  ['disconnected', ['Disconnected', 'danger']],
  ['healthy', ['Healthy', 'good']],
  ['timeout', ['Timed out', 'warning']],
  ['unavailable', ['Unavailable', 'danger']],
  ['checking', ['Checking…', 'neutral']],
  ['unchecked', ['Not checked', 'neutral']],
]);

export const stateInfo = value => states.get(value) ?? ['Unknown', 'neutral'];

function priority(row) {
  if (row.communication === 'disconnected' || row.healthStatus === 'unavailable') return 0;
  if (row.healthStatus === 'timeout') return 1;
  return row.healthStatus === 'healthy' && ['local', 'connected'].includes(row.communication) ? 3 : 2;
}

function byName(a, b) {
  return order.compare(a.name, b.name) || a.nodeId.localeCompare(b.nodeId);
}

function byAttention(a, b) {
  return priority(a) - priority(b) || byName(a, b);
}

function finite(value) {
  return Number.isFinite(value) ? value : null;
}

function nodeRow(node, health) {
  const resources = health?.runtime?.resources;
  const { cpuPercent, heapUsedBytes, heapMaxBytes } = resources?.jvm ?? {};
  const heap = finite(heapMaxBytes) > 0 && Number.isFinite(heapUsedBytes) ? 100 * heapUsedBytes / heapMaxBytes : null;
  return {
    nodeId: node.nodeId, name: node.name || node.nodeId, role: node.role?.trim() || 'Unspecified',
    communication: node.communication, healthStatus: health?.status ?? 'unchecked',
    checkedAt: finite(health?.checkedAt), measuredAt: finite(resources?.measuredAt),
    cpuPercent: finite(cpuPercent), heapPercent: finite(heap),
  };
}

export function joinNodeObservations(membership, health) {
  let partial = [membership, health].some(source => !source?.nodes || source.partial || source.previous);
  function unique(source) {
    const records = new Map();
    for (const row of source?.nodes ?? []) {
      if (!row.nodeId || records.has(row.nodeId)) partial = true;
      else records.set(row.nodeId, row);
    }
    return records;
  }
  const members = unique(membership);
  const results = unique(health);
  const rows = [];
  for (const [id, member] of members) {
    if (!results.has(id)) partial = true;
    rows.push(nodeRow(member, results.get(id)));
  }
  const healthy = rows.filter(row => priority(row) === 3).length;
  return {
    rows, healthyCount: membership?.nodes && health?.nodes ? healthy : null,
    totalCount: membership?.nodes ? rows.length : null, partial: partial || members.size !== results.size,
    membershipObservedAt: finite(membership?.observedAt), healthObservedAt: finite(health?.observedAt),
  };
}

export function selectAttentionNodes(rows) {
  return [...rows].sort(byAttention).slice(0, 6);
}

function healthKey(row) {
  if (priority(row) === 3) return 'healthy';
  return row.healthStatus === 'healthy' ? 'disconnected' : row.healthStatus;
}

export function selectNodePage(rows, options = {}) {
  const { query = '', type, connection, health, sort = 'role', page = 1, restoreNodeId } = options;
  const term = query.trim().toLocaleLowerCase();
  const eligible = rows.filter(row => (!type || type === row.role) && (!connection || connection === row.communication)
    && [row.name, row.role, row.nodeId, stateInfo(row.healthStatus)[0], stateInfo(row.communication)[0]]
      .join(' ').toLocaleLowerCase().includes(term));
  const healthCounts = { all: eligible.length, attention: 0, healthy: 0 };
  for (const row of eligible) {
    if (priority(row) !== 3) healthCounts.attention++;
    const key = healthKey(row);
    healthCounts[key] = (healthCounts[key] ?? 0) + 1;
  }
  const matching = eligible.filter(row => {
    if (!health || health === 'all') return true;
    return health === 'attention' ? priority(row) !== 3 : health === healthKey(row);
  }).sort((a, b) => {
    if (sort === 'name') return byName(a, b);
    if (sort === 'metric') return (b.cpuPercent ?? -Infinity) - (a.cpuPercent ?? -Infinity) || byName(a, b);
    if (sort === 'status') return byAttention(a, b);
    return order.compare(a.role, b.role) || a.role.localeCompare(b.role) || byAttention(a, b);
  });
  const pageCount = Math.max(1, Math.ceil(matching.length / pageSize));
  const index = matching.findIndex(row => row.nodeId === restoreNodeId);
  const current = index >= 0 ? Math.floor(index / pageSize) + 1 : Math.max(1, Math.min(page, pageCount));
  const visible = matching.slice((current - 1) * pageSize, current * pageSize);
  const groups = [];
  for (const row of visible) {
    const label = sort === 'role' ? row.role : '';
    if (groups.at(-1)?.label !== label) groups.push({ label, rows: [] });
    groups.at(-1).rows.push(row);
  }
  return { rows: visible, groups, page: current, pageCount, selectedNodeId: matching[index]?.nodeId ?? null,
    total: matching.length, healthCounts };
}

export function updateJvmSeries(previous, rows, { visibleNodeIds, selectedNodeId }) {
  const visible = new Set(visibleNodeIds);
  const series = new Map();
  for (const { nodeId, measuredAt, cpuPercent, heapPercent } of rows) {
    if (nodeId !== selectedNodeId && !visible.has(nodeId)) continue;
    const points = appendSample(previous.get(nodeId) ?? [], { measuredAt, cpuPercent, heapPercent }, 'measuredAt');
    if (points.length) series.set(nodeId, points);
  }
  return series;
}

export function resolveNodeReturn(step, rows, visibleNodeIds) {
  if (!visibleNodeIds.includes(step.nodeId)) return { focusNodeId: null, panelNodeId: null };
  const panelNodeId = rows.some(row => row.nodeId === step.panelNodeId) ? step.panelNodeId : null;
  return { focusNodeId: step.nodeId, panelNodeId };
}

const metrics = [['cpuPercent', 'JVM CPU'], ['heapPercent', 'JVM heap']];
const columns = ['Node', 'Connection', 'Health', 'JVM CPU', 'JVM heap', 'Measured', 'Summary'];
const shortTime = new Intl.DateTimeFormat(undefined, { timeStyle: 'medium' });
const badge = status => stateBadge(...stateInfo(status));

function nodeMetric(row, samples, key, label, expanded = false) {
  const points = samples.map(sample => ({ timeMs: sample.measuredAt, value: sample[key] }));
  return ui('div', { class: ['node-metric', { expanded }] }, [
    ui('span', measurement(row[key], '%')),
    points.length > 1 && samplePlot(points, { label, unit: '%', compact: true, ceiling: 100 }),
    expanded && [
      points.length <= 1 && ui('small', { class: 'observation' },
        points.length ? 'Waiting for the next measurement' : 'No timed measurements'),
      sampleDetails(label, points, '%'),
    ],
  ]);
}

function quickPanel(row, samples, close) {
  return ui('aside', { id: 'node-summary', class: 'node-summary', 'data-node-id': row.nodeId,
    'aria-labelledby': 'node-summary-name' }, [
    ui('div', { class: 'comparison-heading' }, [
      ui('span', { class: 'observation' }, row.role),
      ui('button', { type: 'button', class: 'data-button', onClick: close, 'data-close-summary': '' }, 'Close'),
    ]),
    ui('h2', { id: 'node-summary-name' }, row.name),
    ui('code', row.nodeId),
    properties([
      ['Connection', badge(row.communication)], ['Health', badge(row.healthStatus)],
      ['Last health check', timestamp(row.checkedAt)], ['JVM measured', timestamp(row.measuredAt)],
    ]),
    ...metrics.map(([key, label]) => ui('div', { key }, [
      ui('h3', label), nodeMetric(row, samples, key, label, true),
    ])),
    ui('a', { class: 'data-button data-button-primary', href: nodeHref(row.nodeId) }, 'Full details'),
  ]);
}

function comparisonRow(row, samples, selected, toggle) {
  const { nodeId, name, role, communication, healthStatus, measuredAt } = row;
  return ui('tr', { key: nodeId, 'data-node-id': nodeId, class: { 'is-selected': selected } }, [
    ui('th', { scope: 'row' }, [
      ui('a', { href: nodeHref(nodeId), title: nodeId }, name),
      ui('small', { class: 'observation' }, role),
    ]),
    ui('td', { 'data-label': 'Connection' }, badge(communication)),
    ui('td', { 'data-label': 'Health' }, badge(healthStatus)),
    ...metrics.map(([key, label]) => ui('td', { 'data-label': label }, nodeMetric(row, samples, key, label))),
    ui('td', { 'data-label': 'Measured' }, measuredAt
      ? ui('time', { datetime: new Date(measuredAt).toISOString() }, shortTime.format(measuredAt)) : '—'),
    ui('td', ui('button', { type: 'button', class: 'data-button quick-view', 'aria-expanded': selected,
      'aria-controls': selected ? 'node-summary' : null, 'aria-label': 'Quick view for ' + name,
      onClick: () => toggle(nodeId) }, 'Quick view')),
  ]);
}

export const NodeComparison = {
  initialize(props) {
    const root = cell(null);
    const selected = cell(null);
    const notice = cell('');
    let series = new Map();
    let restored = false;

    function focusRow(id, quick, scroll) {
      afterUpdate(() => {
        const list = root.value;
        if (!list?.isConnected) return;
        const row = [...list.querySelectorAll('tr[data-node-id]')].find(el => el.dataset.nodeId === id);
        const target = row?.querySelector(quick ? '.quick-view' : 'a') ?? list;
        if (scroll != null) window.scrollTo(0, scroll);
        target.focus({ preventScroll: true });
        const bounds = target.getBoundingClientRect();
        if (bounds.top < 0 || bounds.bottom > window.innerHeight) target.scrollIntoView({ block: 'nearest' });
        const panel = list.querySelector('#node-summary');
        if (!panel || !row) return;
        const box = panel.getBoundingClientRect();
        const focus = target.getBoundingClientRect();
        if (focus.bottom <= box.top || focus.right <= box.left || focus.left >= box.right) return;
        // Keep the saved scroll position when the panel fits beside the focused control.
        if (focus.left >= box.width + 24) {
          panel.style.setProperty('--summary-inset', window.innerWidth - focus.left + 12 + 'px');
        } else {
          window.scrollBy(0, focus.bottom - box.top + 12);
        }
      });
    }

    function close() {
      focusRow(selected.value, true);
      selected.value = null;
    }

    function toggle(id) {
      if (selected.value === id) return close();
      notice.value = '';
      selected.value = id;
      afterUpdate(() => root.value?.querySelector('[data-close-summary]')?.focus({ preventScroll: true }));
    }

    function escape(event) {
      if (event.key === 'Escape' && !event.defaultPrevented && selected.value) close();
    }
    whenMounted(() => window.addEventListener('keydown', escape, { signal: props.signal }));
    whenRemoved(() => window.removeEventListener('keydown', escape));

    onChangeOf(() => props.model, model => {
      if (!model.ready) return;
      const step = !restored && model.restore;
      const visible = model.groups.flatMap(group => group.rows.map(row => row.nodeId));
      if (step) {
        const { focusNodeId, panelNodeId } = resolveNodeReturn(step, model.rows, visible);
        selected.value = panelNodeId;
        if (!focusNodeId || (step.panelNodeId && !panelNodeId)) {
          notice.value = 'The selected node is no longer in this list.';
        }
        if (focusNodeId) focusRow(focusNodeId, step.quick, step.scroll);
        else focusRow(null);
        restored = true;
      } else if (selected.value && !model.rows.some(row => row.nodeId === selected.value)) {
        selected.value = null;
        notice.value = 'The selected node is no longer in this list.';
        focusRow(null);
      }
      series = updateJvmSeries(series, model.rows, { visibleNodeIds: visible, selectedNodeId: selected.value });
    }, { immediate: true });

    return () => {
      const { groups, rows } = props.model;
      const active = rows.find(row => row.nodeId === selected.value);
      return ui('div', { class: 'node-comparison', bind: root, role: 'region', 'aria-label': 'Nodes', tabindex: -1 }, [
        notice.value && ui('p', { class: 'data-notice data-warning', role: 'status' }, notice.value),
        groups.length > 0 && ui('table', { 'aria-label': 'Node comparison' }, [
          ui('thead', ui('tr', columns.map(label => ui('th', { scope: 'col' }, label)))),
          ...groups.map(group => ui('tbody', { key: group.label }, [
            group.label && ui('tr', { class: 'role-heading' },
              ui('th', { colspan: columns.length, scope: 'rowgroup' }, group.label)),
            ...group.rows.map(row => comparisonRow(row, series.get(row.nodeId) ?? [], row.nodeId === selected.value, toggle)),
          ])),
        ]),
        active && quickPanel(active, series.get(active.nodeId) ?? [], close),
      ]);
    };
  },
};
