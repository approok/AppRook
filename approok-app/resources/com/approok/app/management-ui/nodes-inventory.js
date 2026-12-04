import { requestManagement } from './management-api.js';

const pageSize = 24;
const order = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
const numbers = new Intl.NumberFormat();
const decimals = new Intl.NumberFormat(undefined, { maximumFractionDigits: 3 });
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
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
const priority = { danger: 0, warning: 1, good: 2, neutral: 3 };
const stateInfo = value => states.get(value) ?? ['Unknown', 'neutral'];

function cardData(node, health, checking) {
  const jvm = health?.runtime?.resources?.jvm;
  const heapUsed = jvm?.heapUsedBytes;
  const heapMax = jvm?.heapMaxBytes;
  return {
    id: node.nodeId,
    name: node.name || node.nodeId,
    role: node.role,
    health: stateInfo(health?.status ?? (checking ? 'checking' : 'unchecked')),
    connection: stateInfo(node.communication),
    cpu: jvm?.cpuPercent,
    heap: Number.isFinite(heapUsed) && Number.isFinite(heapMax) && heapMax > 0 ? heapUsed / heapMax * 100 : null,
  };
}

function setBadge(element, [label, tone]) {
  element.textContent = label;
  element.className = 'state-badge state-' + tone;
}

function nodeCard(template, row) {
  const card = template.content.firstElementChild.cloneNode(true);
  const link = card.querySelector('a');
  card.dataset.nodeId = row.id;
  link.href = '#nodes?' + new URLSearchParams({ nodeId: row.id });
  link.textContent = row.name;
  const role = card.querySelector('[data-card-role]');
  role.textContent = row.role ?? '';
  role.hidden = !row.role;
  setBadge(card.querySelector('[data-card-health]'), row.health);
  setBadge(card.querySelector('[data-card-link]'), row.connection);
  for (const key of ['cpu', 'heap']) {
    const value = card.querySelector('[data-' + key + ']');
    const meter = value.nextElementSibling;
    value.textContent = Number.isFinite(row[key]) ? decimals.format(row[key]) + '%' : '—';
    meter.hidden = !Number.isFinite(row[key]);
    if (!meter.hidden) meter.value = Math.max(0, Math.min(100, row[key]));
  }
  return card;
}

function selectOptions(select, label, values) {
  const current = select.value;
  const distinct = new Set(values.filter(Boolean));
  if (current) distinct.add(current);
  const options = ['', ...[...distinct].sort(order.compare)];
  if (options.length === select.options.length && options.every((value, index) => value === select.options[index].value)) return;
  select.replaceChildren(...options.map(value => new Option(value || label, value)));
  select.value = current;
}

function statusFilter(label, value, count, active) {
  const button = document.createElement('button');
  button.type = 'button';
  button.className = 'data-button';
  button.dataset.status = value;
  button.setAttribute('aria-pressed', String(active));
  const metric = document.createElement('span');
  metric.className = 'inventory-filter-count';
  metric.textContent = numbers.format(count);
  button.append(label, metric);
  return button;
}

function mountInventory(host, signal) {
  const template = document.getElementById('approok-node-inventory-template');
  host.replaceChildren(template.content.cloneNode(true));
  const one = selector => host.querySelector(selector);
  const search = one('[data-search]');
  const role = one('[data-role]');
  const connection = one('[data-connection]');
  const sort = one('[data-sort]');
  const clear = one('[data-clear]');
  const grid = one('.inventory-grid');
  const filters = one('.inventory-status-filters');
  const previous = one('[data-previous]');
  const next = one('[data-next]');
  const cardTemplate = one('template[data-node-card]');
  const list = { snapshot: null, busy: false, error: '' };
  const health = { byNode: new Map(), busy: false, error: '' };
  let status = '';
  let page = 1;

  function render() {
    const rows = (list.snapshot?.nodes ?? []).map(node => cardData(node, health.byNode.get(node.nodeId), health.busy));
    const context = one('[data-context]');
    context.hidden = !list.snapshot;
    one('[data-node-count]').textContent = rows.length + (rows.length === 1 ? ' node' : ' nodes');
    const observed = one('[data-observation]');
    const observedAt = list.snapshot?.observedAt;
    observed.hidden = !Number.isFinite(observedAt);
    if (!observed.hidden) {
      const time = observed.querySelector('time');
      time.dateTime = new Date(observedAt).toISOString();
      time.textContent = dateTime.format(observedAt);
    }
    for (const [key, action, pending, idle] of [
      ['list', '[data-refresh]', 'Refreshing…', 'Refresh list'],
      ['health', '[data-recheck]', 'Checking health…', 'Recheck health'],
    ]) {
      const state = key === 'list' ? list : health;
      one(action).textContent = state.busy ? pending : idle;
      one(action).disabled = state.busy;
      const notice = one('[data-' + key + '-error]');
      notice.hidden = !state.error;
      notice.textContent = state.error;
    }
    one('[data-partial]').hidden = !rows.some(row => ['Timed out', 'Unavailable'].includes(row.health[0]));
    one('.inventory-browser').hidden = !rows.length;
    const empty = one('[data-empty]');
    empty.hidden = rows.length > 0;
    empty.textContent = list.snapshot ? 'No nodes observed.'
      : list.error ? 'Node inventory is unavailable.' : 'Loading nodes…';
    if (!rows.length) return;

    selectOptions(role, 'All application types', rows.map(row => row.role));
    selectOptions(connection, 'All connections', rows.map(row => row.connection[0]));
    const term = search.value.trim().toLocaleLowerCase();
    const eligible = rows.filter(row => (!role.value || row.role === role.value)
      && (!connection.value || row.connection[0] === connection.value)
      && [row.name, row.role, row.id, row.health[0], row.connection[0]].filter(Boolean)
        .join(' ').toLocaleLowerCase().includes(term));
    const counts = new Map(rows.map(row => [row.health[0], 0]));
    if (status) counts.set(status, 0);
    for (const row of eligible) counts.set(row.health[0], counts.get(row.health[0]) + 1);

    const focus = document.activeElement;
    const focusedFilter = filters.contains(focus) ? focus.dataset.status : undefined;
    const focusedNode = grid.contains(focus) ? focus.closest('[data-node-id]')?.dataset.nodeId : undefined;
    const statusButtons = [statusFilter('All', '', eligible.length, !status),
      ...[...counts].sort(([a], [b]) => order.compare(a, b))
        .map(([label, count]) => statusFilter(label, label, count, status === label))];
    filters.replaceChildren(...statusButtons);
    if (focusedFilter !== undefined) (statusButtons.find(button => button.dataset.status === focusedFilter) ?? search).focus();

    const metric = row => Number.isFinite(row.cpu) ? row.cpu : -Infinity;
    const matching = eligible.filter(row => !status || status === row.health[0]).sort((a, b) => {
      const alphabetical = order.compare(a.name, b.name);
      if (sort.value === 'name') return alphabetical;
      if (sort.value === 'metric') return metric(b) - metric(a) || alphabetical;
      return priority[a.health[1]] - priority[b.health[1]] || alphabetical;
    });
    one('[data-result-count]').textContent = numbers.format(matching.length) + ' of ' + numbers.format(rows.length);
    clear.hidden = !(search.value || role.value || connection.value || status);
    const lastPage = Math.max(1, Math.ceil(matching.length / pageSize));
    page = Math.min(page, lastPage);
    const start = (page - 1) * pageSize;
    const cards = matching.slice(start, start + pageSize).map(row => nodeCard(cardTemplate, row));
    grid.replaceChildren(...cards);
    grid.hidden = cards.length === 0;
    one('.inventory-empty').hidden = cards.length > 0;
    if (focusedNode !== undefined) {
      (cards.find(card => card.dataset.nodeId === focusedNode)?.querySelector('a') ?? (grid.hidden ? search : grid))
        .focus({ preventScroll: true });
    }

    one('.inventory-pages').hidden = lastPage === 1;
    one('[data-page]').textContent = 'Page ' + numbers.format(page) + ' of ' + numbers.format(lastPage);
    previous.disabled = page === 1;
    next.disabled = page === lastPage;
  }

  async function refresh(state, path, apply, errorMessage) {
    if (state.busy || signal.aborted) return;
    state.busy = true;
    state.error = '';
    render();
    try {
      const response = await requestManagement(path, { signal, headers: { Accept: 'application/json' } });
      signal.throwIfAborted();
      if (response.status === 401) {
        host.dispatchEvent(new Event('unauthorized', { bubbles: true }));
        return;
      }
      if (!response.ok) throw new Error('Management request failed');
      const snapshot = await response.json();
      signal.throwIfAborted();
      if (!Array.isArray(snapshot?.nodes)) throw new Error('Invalid node observation');
      apply(snapshot);
    } catch {
      if (!signal.aborted) state.error = errorMessage;
    } finally {
      if (!signal.aborted) {
        state.busy = false;
        render();
      }
    }
  }

  const refreshList = () => refresh(list, 'nodes/list', snapshot => { list.snapshot = snapshot; },
    'Could not load the node list. Try refreshing.');
  const recheckHealth = () => refresh(health, 'nodes/health', snapshot => {
    health.byNode = new Map(snapshot.nodes.map(node => [node.nodeId, node]));
  }, 'Could not check node health. Try again.');
  const listen = (element, event, handler) => element.addEventListener(event, handler, { signal });
  const resetPage = () => { page = 1; render(); };
  const movePage = change => { page += change; render(); grid.focus(); };
  listen(one('[data-refresh]'), 'click', refreshList);
  listen(one('[data-recheck]'), 'click', recheckHealth);
  listen(search, 'input', resetPage);
  for (const select of [role, connection, sort]) listen(select, 'change', resetPage);
  listen(filters, 'click', event => {
    const button = event.target.closest('button[data-status]');
    if (!button) return;
    status = button.dataset.status;
    resetPage();
  });
  listen(clear, 'click', () => {
    search.value = role.value = connection.value = status = '';
    resetPage();
    search.focus();
  });
  listen(previous, 'click', () => movePage(-1));
  listen(next, 'click', () => movePage(1));
  refreshList();
  recheckHealth();
}

customElements.define('approok-node-inventory', class extends HTMLElement {
  #lifecycle;

  connectedCallback() {
    this.#lifecycle = new AbortController();
    mountInventory(this, this.#lifecycle.signal);
  }

  disconnectedCallback() {
    this.#lifecycle.abort();
  }
});
