'use strict';

const root = document.getElementById('ar-catalog');
const el = id => document.getElementById('ar-' + id);
const protocolNames = {http:'HTTP', https:'HTTPS', eventbus:'EventBus', tcp:'TCP', queue:'Queue Manager', mqtt:'MQTT', amqp:'AMQP'};
const filters = {all:'', http:'http,https', bus:'eventbus', tcp:'tcp', queue:'queue'};
const state = {scope:'cluster', filter:'all', query:'', pageCount:1, rows:[], doc:null, section:'input', choice:0};
let listRequest, detailRequest, searchTimer, exampleRows, gateway = {};
const pageSize = 50;

function element(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className) node.className = className;
  return node;
}

function notice(text) {
  el('notice').textContent = text;
  el('notice').hidden = !text;
}

async function get(url, signal) {
  const response = await fetch(url, {signal, credentials:'same-origin', cache:'no-store'});
  if (!response.ok) throw new Error(response.status === 403 || response.status === 401
    ? 'Bu kataloğu okumak için yetki gerekiyor.' : 'Katalog okunamadı (HTTP ' + response.status + ').');
  return response.json();
}

function address(row) {
  return ['http','https'].includes(row.protocol) ? row.operation + ' ' + row.address : row.address;
}

function remember() {
  const params = new URLSearchParams({scope:state.scope, filter:state.filter});
  if (state.query) params.set('q',state.query);
  if (state.doc) {
    params.set('id',state.doc.id);
    params.set('variant',state.doc.variant);
    params.set('section',state.section);
  }
  history.replaceState(null,'','#' + params);
}

function renderList(total) {
  const rows = el('rows');
  rows.replaceChildren();
  for (const row of state.rows) {
    const button = element('button','','ar-row');
    button.type = 'button';
    button.dataset.id = row.id;
    button.dataset.variant = row.variant;
    button.dataset.proto = ({https:'http',eventbus:'bus'})[row.protocol] || row.protocol;
    button.setAttribute('aria-pressed',String(state.doc?.id === row.id && state.doc?.variant === row.variant));
    button.append(element('span',protocolNames[row.protocol] || row.protocol,'ar-protocol'),
      element('strong',row.summary),element('code',address(row)));
    if (state.rows.some(other=>other.id === row.id && other.variant !== row.variant)) {
      button.append(element('small','Sürüm ' + row.variant.slice(0,8) + ' · ' + row.sources.map(s=>s.nodeName).join(', ')));
    }
    rows.append(button);
  }
  if (!total) rows.append(element('p','Bu kapsam ve aramada belgelenmiş kanal bulunamadı.','ar-empty'));
  el('count').textContent = total + ' kayıt';
  el('more').hidden = state.rows.length >= total;
}

async function load(preferred, refresh = false) {
  listRequest?.abort();
  detailRequest?.abort();
  const request = listRequest = new AbortController();
  const previous = state.doc;
  if (!refresh) {
    state.doc = null; state.rows = [];
    el('rows').replaceChildren(); el('detail').hidden = true; el('more').hidden = true;
    el('count').textContent = 'Yükleniyor…';
  }
  try {
    let total, pending = 0;
    const protocol = filters[state.filter];
    if (state.scope === 'examples') {
      if (!exampleRows) exampleRows = await get('examples.json',request.signal);
      const fold = v => v.toLocaleLowerCase('tr').replaceAll('ı','i');
      const q = fold(state.query.trim());
      state.rows = exampleRows.filter(row=>(!protocol || protocol.split(',').includes(row.protocol)) &&
        fold([row.summary,row.description,row.service,row.address,row.operation].join(' ')).includes(q));
      total = state.rows.length; gateway = {};
      el('cluster').textContent = 'Örnek küme';
    } else {
      const rows = [];
      for (let page = 0; page < state.pageCount; page++) {
        const params = new URLSearchParams({scope:state.scope, protocol, q:state.query, offset:page*pageSize, limit:pageSize});
        const result = await get('api/v1/channels?' + params, request.signal);
        if (request.signal.aborted) return;
        rows.push(...result.entries);
        total = result.total;
        pending = result.pendingNodes.length;
        gateway = result.gateway;
        el('cluster').textContent = result.cluster;
        if (rows.length >= total) break;
      }
      state.rows = rows;
    }
    if (request.signal.aborted) return;
    notice(pending ? pending + ' düğümden belge alınamadı. Liste yenilenecek.' : '');
    const wanted = preferred || (refresh ? previous : null);
    const selected = wanted && state.rows.find(r=>r.id === wanted.id && r.variant === wanted.variant);
    const first = selected || state.rows[0];
    renderList(total);
    if (refresh && selected && previous?.id === selected.id && previous?.variant === selected.variant) {
      state.doc.sources = selected.sources;
      renderSources(); return;
    }
    if (wanted?.id && !selected && state.scope !== 'examples' && total > state.rows.length) {
      await select(wanted, wanted.section || state.section);
    } else if (first) await select(first, selected ? (wanted.section || state.section) : 'input');
    else { state.doc = null; el('detail').hidden = true; remember(); }
  } catch (error) {
    if (request.signal.aborted) return;
    notice(error.message); el('count').textContent = 'Erişilemiyor';
  }
}

async function select(row, section = 'input') {
  detailRequest?.abort();
  const request = detailRequest = new AbortController();
  state.doc = null;
  el('detail').hidden = true;
  try {
    const params = new URLSearchParams({scope:state.scope,id:row.id,variant:row.variant});
    const doc = state.scope === 'examples' ? row : await get('api/v1/channel?' + params, request.signal);
    if (request.signal.aborted) return;
    state.doc = doc; state.choice = 0; state.section = section;
    el('kind').textContent = protocolNames[doc.protocol] || doc.protocol;
    el('service').textContent = doc.service; el('title').textContent = doc.summary;
    el('address').textContent = address(doc); el('description').textContent = doc.description;
    el('schema-box').open = false;
    renderSources(); renderBody();
    root.querySelectorAll('[data-id]').forEach(b=>b.setAttribute('aria-pressed',
      String(b.dataset.id === row.id && b.dataset.variant === row.variant)));
    el('detail').hidden = false; remember();
  } catch (error) { if (!request.signal.aborted) notice(error.message); }
}

function renderSources() {
  const doc = state.doc;
  el('node').textContent = doc.sources.map(s=>(s.nodeName || s.nodeId) + (s.binding ? ' · '+s.binding : '')).join(', ');
  const links = el('gateway');
  links.replaceChildren();
  if (['http','https'].includes(doc.protocol)) for (const [key, label] of [['swaggerUi','Gateway Swagger UI'],['openApi','OpenAPI 3.1.2']]) {
    if (!gateway[key]) continue;
    const link = element('a',label);
    link.href = gateway[key]; link.target = '_blank'; link.rel = 'noopener noreferrer'; links.append(link);
  }
  links.hidden = !links.childElementCount;
}

function renderBody() {
  const doc = state.doc;
  const section = state.section;
  root.querySelectorAll('[data-section]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.section === section)));
  const isError = section === 'error';
  const choices = section === 'output' ? doc.responses : isError ? doc.exceptions : [];
  const selector = el('choice');
  selector.replaceChildren();
  choices.forEach((c,index)=>selector.add(new Option(isError ? c.type+' → '+c.responseCode : c.code+' · '+c.description,index)));
  selector.value = String(state.choice);
  el('choice-label').hidden = choices.length < 2;
  el('choice-caption').textContent = isError ? 'Hata eşlemesi' : 'Yanıt kodu';
  const selected = choices[state.choice];
  const response = isError ? doc.responses.find(r=>r.code === selected?.responseCode) : selected;
  const msg = section === 'input' ? doc.input : response?.message;
  const outcome = el('outcome');
  outcome.hidden = section === 'input'; outcome.dataset.error = String(isError);
  outcome.textContent = selected
    ? (isError ? selected.type+' → '+selected.responseCode : selected.code) + ' · ' + selected.description
    : (isError ? 'Hata eşlemesi tanımlanmamış.' : 'Yanıt tanımlanmamış.');
  const fields = el('fields'); fields.replaceChildren();
  function field(name, detail) {
    const row = element('div','','ar-field');
    row.append(element('code',name),element('span',detail)); fields.append(row);
  }
  for (const f of msg?.fields || []) field(f.name,[f.location.toLowerCase(),f.schema.type || f.schema.title,
    f.required ? 'zorunlu' : 'isteğe bağlı',f.description].filter(Boolean).join(' · '));
  const payload = msg?.payload;
  for (const [name,schema] of Object.entries(payload?.schema?.properties || {})) {
    field(name,[schema.type || schema.title, payload.schema.required?.includes(name) ? 'zorunlu' : ''].filter(Boolean).join(' · '));
  }
  el('media').textContent = payload?.mediaType || '';
  el('example').textContent = payload?.example ?? (payload ? 'Örnek verilmemiş.' : 'Gövde tanımlanmamış.');
  el('schema-box').hidden = !payload;
  el('schema').textContent = payload?.schema?.['x-schema-unavailable']
    ? payload.schema.title + ' için şema üretilemiyor.' : JSON.stringify(payload?.schema,null,2) || '';
}

function changeView() {
  state.pageCount = 1; state.scope = el('scope').value; state.query = el('query').value;
  root.querySelectorAll('[data-filter]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.filter === state.filter)));
  remember(); load();
}
root.addEventListener('click',event=>{
  const button = event.target.closest('button'); if (!button) return;
  if (button.dataset.filter) { state.filter = button.dataset.filter; changeView(); }
  else if (button.dataset.section && state.doc) {
    state.section = button.dataset.section; state.choice = 0; el('schema-box').open = false; renderBody(); remember();
  } else if (button.dataset.id) {
    const row = state.rows.find(r=>r.id === button.dataset.id && r.variant === button.dataset.variant);
    if (row) select(row);
  } else if (button === el('more')) { state.pageCount++; load(state.doc); }
});
el('scope').addEventListener('change',changeView);
el('query').addEventListener('input',()=>{clearTimeout(searchTimer); searchTimer = setTimeout(changeView,150);});
el('choice').addEventListener('change',()=>{state.choice = Number(el('choice').value); renderBody();});

function restore() {
  const hash = new URLSearchParams(location.hash.slice(1));
  state.scope = ['local','examples'].includes(hash.get('scope')) ? hash.get('scope') : 'cluster';
  state.filter = Object.hasOwn(filters,hash.get('filter')) ? hash.get('filter') : 'all';
  state.query = hash.get('q') || ''; state.pageCount = 1;
  el('scope').value = state.scope; el('query').value = state.query;
  root.querySelectorAll('[data-filter]').forEach(b=>b.setAttribute('aria-pressed',String(b.dataset.filter === state.filter)));
  const section = ['output','error'].includes(hash.get('section')) ? hash.get('section') : 'input';
  load({id:hash.get('id'), variant:hash.get('variant'), section});
}
el('base').textContent = new URL('.',location.href).pathname;
window.addEventListener('hashchange',restore);
restore();
setInterval(()=>{if (!document.hidden && state.scope !== 'examples') load(null,true);},10000);
