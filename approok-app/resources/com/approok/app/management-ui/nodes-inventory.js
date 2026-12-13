import { requestManagement } from './management-api.js';
import { afterUpdate, cell, mountUi, ui } from './management-dom.js';
import { joinNodeObservations, NodeComparison, selectNodePage, stateInfo } from './node-presentation.js';

const order = new Intl.Collator(undefined, { numeric: true, sensitivity: 'base' });
const numbers = new Intl.NumberFormat();
const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });

function selectOptions(select, label, values, display = value => value) {
  const current = select.value;
  const distinct = new Set(values.filter(Boolean));
  if (current) distinct.add(current);
  const options = ['', ...[...distinct].sort(order.compare)];
  if (options.length === select.options.length && options.every((value, index) => value === select.options[index].value)) return;
  select.replaceChildren(...options.map(value => new Option(value ? display(value) : label, value)));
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
  const grid = one('.inventory-comparison');
  const filters = one('.inventory-status-filters');
  const previous = one('[data-previous]');
  const next = one('[data-next]');
  const list = { snapshot: null, busy: false, error: '' };
  const health = { snapshot: null, busy: false, error: '' };
  const model = cell({ ready: false, groups: [], rows: [] });
  mountUi(grid, { initialize: () => () => ui(NodeComparison, { model: model.value, signal }) });
  let status = '';
  let page = 1;
  let restore = null;

  host.capture = () => ({ query: search.value, type: role.value, connection: connection.value,
    sort: sort.value, health: status, page });
  host.restore = step => {
    restore = step;
    search.value = step.query;
    sort.value = step.sort;
    status = step.health;
    page = step.page;
    render();
  };

  function render() {
    const snapshot = state => state.snapshot && { ...state.snapshot, previous: !!state.error };
    const report = joinNodeObservations(snapshot(list), snapshot(health));
    const { rows } = report;
    const ready = [list, health].every(state => state.snapshot || state.error);
    const checked = report.healthObservedAt;
    one('[data-checked]').textContent = Number.isFinite(checked) ? 'Health checked ' + dateTime.format(checked) : '';
    const context = one('[data-context]');
    context.hidden = !list.snapshot;
    one('[data-node-count]').textContent = (report.healthyCount == null ? '—' : report.healthyCount + ' / ' + rows.length) + ' healthy';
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
      notice.textContent = state.error && state.snapshot ? state.error + ' Showing the previous observation.' : state.error;
    }
    one('[data-partial]').hidden = !ready || !report.partial;
    one('.inventory-browser').hidden = !list.snapshot && !ready;
    const empty = one('[data-empty]');
    empty.hidden = rows.length > 0;
    empty.textContent = list.snapshot ? 'No nodes observed.'
      : list.error ? 'Node inventory is unavailable.' : 'Loading nodes…';

    selectOptions(role, 'All application types', [...rows.map(row => row.role), restore?.type]);
    selectOptions(connection, 'All connections', [...rows.map(row => row.communication), restore?.connection],
      value => stateInfo(value)[0]);
    if (restore) {
      role.value = restore.type;
      connection.value = restore.connection;
    }
    const result = selectNodePage(rows, { ...host.capture(), restoreNodeId: ready && restore?.nodeId });
    const counts = result.healthCounts;
    const focus = document.activeElement;
    const focusedFilter = filters.contains(focus) ? focus.dataset.status : undefined;
    const states = new Set([...Object.keys(counts), status || 'all']);
    const labels = new Map([['all', 'All'], ['attention', 'Attention']]);
    const statusButtons = [...states].map(key => statusFilter(labels.get(key) ?? stateInfo(key)[0],
      key, counts[key] ?? 0, key === (status || 'all')));
    filters.replaceChildren(...statusButtons);
    if (focusedFilter !== undefined) (statusButtons.find(button => button.dataset.status === focusedFilter) ?? search).focus();

    one('[data-result-count]').textContent = numbers.format(result.total) + ' of ' + numbers.format(rows.length);
    clear.hidden = !(search.value || role.value || connection.value || status);
    if (!restore || ready) page = result.page;
    model.value = { rows, groups: result.groups, ready, restore };
    if (ready) restore = null;
    one('.inventory-empty').hidden = !rows.length || result.rows.length > 0;
    one('.inventory-pages').hidden = result.pageCount === 1;
    one('[data-page]').textContent = 'Page ' + numbers.format(result.page) + ' of ' + numbers.format(result.pageCount);
    previous.disabled = result.page === 1;
    next.disabled = result.page === result.pageCount;
  }

  async function refresh(state, path, errorMessage) {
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
      state.snapshot = snapshot;
    } catch {
      if (!signal.aborted) state.error = errorMessage;
    } finally {
      if (!signal.aborted) {
        state.busy = false;
        render();
      }
    }
  }

  const refreshList = () => refresh(list, 'nodes/list', 'Could not load the node list. Try refreshing.');
  const recheckHealth = () => refresh(health, 'nodes/health', 'Could not check node health. Try again.');
  const listen = (element, event, handler) => element.addEventListener(event, handler, { signal });
  const resetPage = () => { restore = null; page = 1; render(); };
  const movePage = change => { page += change; render(); afterUpdate(() => grid.focus()); };
  listen(one('[data-refresh]'), 'click', refreshList);
  listen(one('[data-recheck]'), 'click', recheckHealth);
  listen(search, 'input', resetPage);
  for (const select of [role, connection, sort]) listen(select, 'change', resetPage);
  listen(filters, 'click', event => {
    const button = event.target.closest('button[data-status]');
    if (!button) return;
    status = button.dataset.status === 'all' ? '' : button.dataset.status;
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
    delete this.capture;
    delete this.restore;
  }
});
