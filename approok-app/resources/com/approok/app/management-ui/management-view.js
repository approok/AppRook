import { afterUpdate, cell, mutable, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { requestManagement } from './management-api.js';

const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
const numbers = new Intl.NumberFormat();
const decimals = new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 });
const listenerStates = {
  binding: ['Binding', 'warning'],
  listening: ['Listening', 'good'],
  stopping: ['Stopping', 'warning'],
  stopped: ['Stopped', 'neutral'],
  failed: ['Failed', 'danger'],
};

export function stateBadge(label, tone = 'neutral') {
  return ui('span', { class: ['state-badge', 'state-' + tone] }, label);
}

export function listenerState(state) {
  return stateBadge(...listenerStatus(state));
}

export function listenerStatus(state) {
  return listenerStates[state] ?? ['Unknown', 'neutral'];
}

export function timestamp(value) {
  if (!Number.isFinite(value)) return '—';
  return ui('time', { datetime: new Date(value).toISOString() }, dateTime.format(value));
}

export function observation(value, label = 'Observed') {
  return Number.isFinite(value) && ui('p', { class: 'observation' }, [label + ' ', timestamp(value)]);
}

export function properties(entries) {
  return ui('dl', { class: 'data-fields' }, entries.map(([label, value]) => ui('div', { key: label }, [
    ui('dt', label),
    ui('dd', value ?? '—'),
  ])));
}

export function errorMessage(message) {
  return message && ui('p', { class: 'data-notice data-error', role: 'alert' }, message);
}

export function action(label, busyLabel, busy, onClick, primary = false) {
  return ui('button', {
    type: 'button', class: ['data-button', { 'data-button-primary': primary }], disabled: busy, onClick,
  }, busy ? busyLabel : label);
}

export function actionLink(href, label) {
  return ui('a', { class: 'data-button', href }, label);
}

export function actionBar(context, actions) {
  return ui('div', { class: 'management-action-bar' }, [
    context && ui('div', { class: 'management-action-context' }, [
      ui('span', { class: 'management-action-clock', 'aria-hidden': 'true' }),
      ui('div', { role: 'status' }, context),
    ]),
    ui('div', { class: 'management-actions', role: 'group', 'aria-label': 'Actions' }, actions),
  ]);
}

export function count(value, unavailable = '—') {
  return Number.isFinite(value) ? numbers.format(value) : unavailable;
}

export function measurement(value, suffix) {
  return Number.isFinite(value) ? decimals.format(value) + suffix : '—';
}

export function percentageOf(value, total) {
  return Number.isFinite(value) && Number.isFinite(total) && total > 0 ? value / total * 100 : null;
}

export function socketAddress(address) {
  if (!address || (!address.host && !address.path)) return '—';
  if (address.path) return address.path;
  const host = address.host.includes(':') && !address.host.startsWith('[') ? '[' + address.host + ']' : address.host;
  return address.port == null ? host : host + ':' + address.port;
}

export function nodeName(node) {
  return node.name || node.nodeId;
}

export function nodeHref(id) {
  return '#nodes?' + new URLSearchParams({ nodeId: id });
}

export function nodeLink(node) {
  return ui('a', { href: nodeHref(node.nodeId) }, nodeName(node));
}

export function consumerTopicLabel(topic) {
  const match = /^([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})-(.+)$/is.exec(topic);
  if (!match) return null;
  const [, uuid, name] = match;
  return ui('span', { class: 'consumer-topic-label', title: topic }, [
    ui('span', { class: 'consumer-topic-name' }, name),
    ui('span', { class: 'consumer-topic-uuid' }, uuid),
  ]);
}

export const CopyConsumerTopic = {  initialize(props) {
    const status = cell('');

    async function copy() {
      status.value = '';
      try {
        await navigator.clipboard.writeText(props.topic);
        status.value = 'copied';
      } catch {
        status.value = 'unavailable';
      }
    }

    return () => [
      ui('button', {
        type: 'button', class: 'data-button consumer-topic-copy', 'data-copy-status': status.value,
        'aria-label': 'Copy full topic name ' + props.topic,
        title: status.value === 'copied' ? 'Copied' : 'Copy full topic name',
        onClick: copy,
      }, ui('span', { 'aria-hidden': 'true' }, status.value === 'copied' ? '✓' : status.value === 'unavailable' ? '!' : '')),
      ui('span', { class: 'screen-reader-only', role: 'status' }, status.value === 'copied'
        ? 'Full topic name copied.' : status.value === 'unavailable' ? 'Could not copy the full topic name.' : ''),
    ];
  },
};

export function tablePanel(label, table) {
  return ui('div', { class: 'data-panel data-table-scroll', tabindex: '0', role: 'region', 'aria-label': label }, table);
}

const inventoryPageSize = 24;
const inventoryOrder = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
const inventoryPriority = { danger: 0, warning: 1, good: 2, local: 2, neutral: 3 };

function filterChoices(item, key) {
  return [item.filters?.[key]].flat().filter(Boolean)
    .map(choice => typeof choice === 'string' ? { value: choice, label: choice } : choice)
    .filter(choice => choice.value);
}

function inventoryCard(item) {
  const [status, tone] = item.status;
  const title = item.titleContent ?? item.title;
  return ui('li', { class: 'data-panel inventory-card', key: item.id }, [
    ui('div', { class: 'inventory-card-header' }, [
      ui('div', { class: 'inventory-card-identity' }, [
        ui('span', { class: 'inventory-card-symbol', 'aria-hidden': 'true' }),
        ui('div', [
          ui('h3', item.href ? ui('a', { href: item.href, 'aria-label': item.titleContent ? item.title : null }, title) : title),
          item.subtitle && ui('p', { class: 'node-role' }, item.subtitle),
        ]),
      ]),
      ui('span', { class: 'inventory-card-state' }, stateBadge(status, tone)),
    ]),
    item.note && ui('p', { class: 'observation' }, item.note),
    ui('dl', { class: 'inventory-card-fields' }, item.fields.map(([label, value, percent]) => ui('div', { key: label }, [
      ui('dt', label),
      ui('dd', [
        value ?? '—',
        Number.isFinite(percent) && ui('meter', { min: 0, max: 100, value: Math.max(0, Math.min(100, percent)), 'aria-hidden': 'true' }),
      ]),
    ]))),
    item.action && ui('div', { class: 'inventory-card-actions' }, item.action),
  ]);
}

export const InventoryGrid = {  initialize(props) {
    const query = cell('');
    const searchInput = cell(null);
    const grid = cell(null);
    const status = cell('');
    const selected = mutable({});
    const sort = cell('status');
    const page = cell(1);
    const inventory = selectValue(() => props.items.map(item => {
      const filters = Object.fromEntries(props.filters.map(([key]) => [key, filterChoices(item, key)]));
      const filterTerms = Object.values(filters).flat().flatMap(({ value, label }) => [value, label]);
      const search = [item.title, item.subtitle, item.id, item.status[0], ...(item.search ?? []), ...filterTerms]
        .filter(Boolean).join(' ').toLocaleLowerCase();
      return { item, filters, search };
    }));
    const eligible = selectValue(() => {
      const term = query.value.trim().toLocaleLowerCase();
      return inventory.value.filter(({ filters, search }) => search.includes(term) &&
        props.filters.every(([key]) => !selected[key] || filters[key].some(choice => choice.value === selected[key])))
        .map(({ item }) => item);
    });
    const facetOptions = selectValue(() => new Map(props.filters.map(([key]) => {
      const values = new Map();
      for (const { filters } of inventory.value) {
        for (const { value, label } of filters[key]) {
          const previous = values.get(value);
          if (!previous || previous === value) values.set(value, label || value);
        }
      }
      return [key, values];
    })));
    const statusCounts = selectValue(() => {
      const counts = new Map(props.items.map(item => [item.status[0], 0]));
      if (status.value) counts.set(status.value, 0);
      for (const item of eligible.value) counts.set(item.status[0], counts.get(item.status[0]) + 1);
      return [...counts].sort(([a], [b]) => inventoryOrder.compare(a, b));
    });
    const results = selectValue(() => eligible.value.filter(item => !status.value || item.status[0] === status.value)
      .sort((a, b) => {
        const alphabetical = inventoryOrder.compare(a.title, b.title);
        if (sort.value === 'name') return alphabetical;
        if (sort.value === 'metric') {
          const rate = item => Number.isFinite(item.metric) ? item.metric : -Infinity;
          return (rate(b) - rate(a)) || alphabetical;
        }
        return (inventoryPriority[a.status[1]] - inventoryPriority[b.status[1]]) || alphabetical;
      }));
    const lastPage = selectValue(() => Math.max(1, Math.ceil(results.value.length / inventoryPageSize)));
    onChangeOf(lastPage, total => { page.value = Math.min(page.value, total); });
    const hasFilters = selectValue(() => Boolean(query.value || status.value || Object.values(selected).some(Boolean)));
    const option = (value, label = value) => ui('option', { key: value, value }, label);

    function select(label, current, update, options) {
      return ui('select', { 'aria-label': label, value: current,
        onChange: event => { update(event.target.value); page.value = 1; } }, options);
    }

    function filterSelect([key, label, all]) {
      const values = new Map(facetOptions.value.get(key));
      const current = selected[key] ?? '';
      if (current && !values.has(current)) values.set(current, current);
      const labels = new Map();
      for (const name of values.values()) labels.set(name, (labels.get(name) ?? 0) + 1);
      const options = [...values].map(([value, name]) => [value, labels.get(name) > 1 ? name + ' (' + value + ')' : name])
        .sort((a, b) => inventoryOrder.compare(a[1], b[1]));
      return select(label, current, value => { selected[key] = value; },
        [option('', all), ...options.map(([value, name]) => option(value, name))]);
    }

    function statusFilter(value, label, amount) {
      return ui('button', { key: value, type: 'button', class: 'data-button', 'aria-pressed': status.value === value,
        onClick: () => { status.value = value; page.value = 1; } }, [label, ui('span', { class: 'inventory-filter-count' }, count(amount))]);
    }

    function clear() {
      query.value = '';
      status.value = '';
      for (const key of Object.keys(selected)) delete selected[key];
      page.value = 1;
      searchInput.value?.focus();
    }

    function movePage(change) {
      page.value += change;
      afterUpdate(() => grid.value?.focus());
    }

    return () => {
      const start = (page.value - 1) * inventoryPageSize;
      const entries = results.value.slice(start, start + inventoryPageSize);
      return ui('section', { class: 'inventory-browser', 'aria-label': props.label }, [
        ui('div', { class: 'inventory-toolbar data-panel' }, [
          ui('div', { class: 'inventory-fields' }, [
            ui('input', { bind: searchInput, type: 'search', 'aria-label': props.searchLabel, placeholder: props.searchLabel + '…', value: query.value,
              onInput: event => { query.value = event.target.value; page.value = 1; } }),
            ...props.filters.map(filterSelect),
            select('Sort results', sort.value, value => { sort.value = value; }, [
              option('status', 'Attention first'), option('name', 'Name A–Z'),
              props.metricLabel && option('metric', props.metricLabel),
            ]),
          ]),
          ui('div', { class: 'inventory-toolbar-footer' }, [
            ui('div', { class: 'inventory-status-filters', role: 'group', 'aria-label': props.statusLabel + ' filter' }, [
              statusFilter('', 'All', eligible.value.length),
              ...statusCounts.value.map(([label, amount]) => statusFilter(label, label, amount)),
            ]),
            ui('div', { class: 'inventory-results' }, [
              ui('span', { class: 'observation', role: 'status' }, count(results.value.length) + ' of ' + count(props.items.length)),
              hasFilters.value && ui('button', { type: 'button', class: 'data-button', onClick: clear }, 'Clear filters'),
            ]),
          ]),
        ]),
        entries.length ? ui('ul', { bind: grid, class: 'inventory-grid', tabindex: '-1' }, entries.map(inventoryCard))
          : ui('p', { class: 'data-panel data-empty inventory-empty' }, 'No results match the current filters.'),
        lastPage.value > 1 && ui('nav', { class: 'inventory-pages', 'aria-label': props.label + ' pages' }, [
          ui('button', { type: 'button', class: 'data-button', disabled: page.value === 1,
            onClick: () => movePage(-1) }, 'Previous'),
          ui('span', { class: 'observation', role: 'status' }, 'Page ' + count(page.value) + ' of ' + count(lastPage.value)),
          ui('button', { type: 'button', class: 'data-button', disabled: page.value === lastPage.value,
            onClick: () => movePage(1) }, 'Next'),
        ]),
      ]);
    };
  },
};

export function partialNotice(snapshot, labelNode, subject) {
  if (!snapshot?.partial) return null;
  return ui('aside', { class: 'data-notice data-warning observation-notice', role: 'status' }, [
    ui('p', 'Partial observation. Some nodes did not report ' + subject + '.'),
    ui('ul', snapshot.unobservedNodes.map(node => ui('li', { key: node.nodeId }, [
      labelNode(node.nodeId),
      node.status === 'timeout' ? stateBadge('Timed out', 'warning') : stateBadge('Unavailable', 'danger'),
    ]))),
  ]);
}

export function useManagementData(emit) {
  const lifecycle = new AbortController();
  whenRemoved(() => lifecycle.abort());

  async function get(path, signal = lifecycle.signal) {
    const response = await requestManagement(path, { signal, headers: { Accept: 'application/json' } });
    signal.throwIfAborted();
    if (!response.ok) {
      const error = new Error('Management request failed');
      error.status = response.status;
      if (response.status === 401) {
        emit('unauthorized');
      } else if (response.headers.get('Content-Type')?.includes('application/json')) {
        error.data = await response.json().catch(() => null);
        signal.throwIfAborted();
      }
      throw error;
    }
    return response.json();
  }

  return { get, signal: lifecycle.signal };
}

export function useTimelineRefresh(signal, load, interval) {
  const mode = cell('live');
  const loading = cell(false);
  let timer;
  let request;

  function cancel() {
    clearTimeout(timer);
    request?.abort();
    request = null;
    loading.value = false;
  }

  async function refresh() {
    if (signal.aborted || (mode.value === 'live' && document.hidden)) return;
    cancel();
    const controller = new AbortController();
    request = controller;
    loading.value = true;
    try {
      await load(AbortSignal.any([signal, controller.signal]), mode.value);
    } finally {
      if (request === controller) {
        request = null;
        loading.value = false;
        const delay = interval();
        if (!signal.aborted && mode.value === 'live' && !document.hidden && delay > 0) {
          timer = setTimeout(refresh, delay);
        }
      }
    }
  }

  function setMode(next) {
    if (mode.value === next) return;
    cancel();
    mode.value = next;
  }

  function toggle() {
    if (mode.value === 'live') setMode('paused');
    else {
      setMode('live');
      return refresh();
    }
  }

  function onVisibility() {
    if (mode.value !== 'live') return;
    if (document.hidden) cancel();
    else if (interval() > 0) refresh();
  }

  whenMounted(() => document.addEventListener('visibilitychange', onVisibility));
  whenRemoved(() => {
    cancel();
    document.removeEventListener('visibilitychange', onVisibility);
  });
  return { mode, loading, refresh, setMode, toggle };
}

export function timelineRefreshControl(refresh, intervalMs = 0) {
  const [status, label] = {
    live: [intervalMs > 0 ? 'Auto-refresh · every ' + intervalMs / 1000 + ' s' : 'Live updates', 'Pause updates'],
    paused: ['Updates paused', 'Resume updates'],
    fixed: ['Fixed range', 'Show recent'],
  }[refresh.mode.value];
  return ui('div', { class: 'timeline-refresh-control' }, [
    ui('span', { class: 'observation', role: 'status' }, status),
    action(label, label, false, refresh.toggle),
  ]);
}

export function useManagementInventory(emit, path, selectedId, detailParameter = 'id') {
  const { get, signal } = useManagementData(emit);
  const inventory = mutable({ data: null, loading: false, error: null });
  const detail = mutable({ data: null, loading: false, error: null });
  let detailSignal;

  async function loadInventory() {
    if (inventory.loading) return;
    inventory.loading = true;
    inventory.error = null;
    try {
      inventory.data = await get(path + '/list');
    } catch (failure) {
      if (!signal.aborted) inventory.error = failure;
    } finally {
      inventory.loading = false;
    }
  }

  async function refreshDetail() {
    const id = selectedId();
    const requestSignal = detailSignal;
    if (id == null || detail.loading || requestSignal.aborted) return;
    detail.loading = true;
    detail.error = null;
    try {
      const data = await get(path + '/detail?' + detailParameter + '=' + encodeURIComponent(id), requestSignal);
      if (!requestSignal.aborted) detail.data = data;
    } catch (failure) {
      if (!requestSignal.aborted) {
        detail.error = failure;
        if (failure.status === 400 || failure.status === 404) detail.data = null;
      }
    } finally {
      if (!requestSignal.aborted) detail.loading = false;
    }
  }

  onChangeOf(selectedId, (id, _, onCleanup) => {
    detail.data = null;
    detail.error = null;
    detail.loading = false;
    if (id == null) {
      if (!inventory.data) loadInventory();
      return;
    }
    const controller = new AbortController();
    detailSignal = controller.signal;
    onCleanup(() => controller.abort());
    refreshDetail();
  }, { immediate: true });

  return { get, inventory, detail, loadInventory, refreshDetail };
}

export function decorativeTopology(diagonal = false) {
  return ui('div', { class: 'topology', 'aria-hidden': 'true' }, [
    ui('div', { class: 'topology-ring topology-ring-outer' }),
    ui('div', { class: 'topology-ring topology-ring-inner' }),
    ui('div', { class: 'topology-core' }, ui('span', { class: 'brand-mark' })),
    ui('span', { class: 'topology-node topology-node-north' }),
    ui('span', { class: 'topology-node topology-node-east' }),
    ui('span', { class: 'topology-node topology-node-south' }),
    ui('span', { class: 'topology-node topology-node-west' }),
    diagonal && ui('span', { class: 'topology-node topology-node-northwest' }),
    diagonal && ui('span', { class: 'topology-node topology-node-southeast' }),
  ]);
}

export function pageBanner(section) {
  return ui('div', { class: 'management-banner' }, [
    ui('div', { class: 'management-banner-copy' }, [
      ui('h1', section.title),
      ui('p', section.description),
    ]),
    ui('div', { class: 'management-banner-art', 'aria-hidden': 'true' }, decorativeTopology(true)),
  ]);
}
