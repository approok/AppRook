import { afterUpdate, cell, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { action, actionBar, count, errorMessage, measurement, observation, tablePanel, useManagementData } from './management-view.js';
import { TrafficHistoryView } from './traffic-history-view.js';
import { PerformanceHistoryView } from './performance-history-view.js';

const protocols = {
  HTTP: { label: 'HTTP', unit: ' requests/min', bend: 26 },
  EVENTBUS: { label: 'EventBus', unit: ' messages/min', bend: 52 },
  TCP: { label: 'TCP', unit: ' bytes/min', bend: 78 },
};
const protocolNames = Object.keys(protocols);
const pollInterval = 10_000;
const minMapWidth = 280;
const regionNames = new Intl.DisplayNames([document.documentElement.lang || 'en'], { type: 'region', fallback: 'code' });
const rate = route => measurement(route.ratePerMinute, protocols[route.protocol].unit);
const nodeKey = id => 'node:' + id;
const sourceKey = (id, country) => 'ingress:' + JSON.stringify([id, country]);
const hasTraffic = value => Number.isFinite(value) && value > 0;

function ingressTotal(groups) {
  return {
    uniqueIps: groups.reduce((sum, group) => sum + group.uniqueIps, 0),
    requestsPerMinute: groups.reduce((sum, group) => sum + group.requestsPerMinute, 0),
  };
}

function groupIngress(gateway) {
  const countries = [];
  const unlocated = [];
  for (const group of gateway.groups) {
    if (group.countryCode === 'PRIVATE' || group.countryCode === 'UNKNOWN') {
      unlocated.push({
        ...group,
        name: group.countryCode === 'PRIVATE' ? 'Private network' : 'Unknown country',
      });
    } else {
      countries.push({
        ...group,
        name: /^[A-Z]{2}$/.test(group.countryCode) ? regionNames.of(group.countryCode) : group.countryCode,
      });
    }
  }
  countries.sort((a, b) => b.requestsPerMinute - a.requestsPerMinute || b.uniqueIps - a.uniqueIps ||
    a.countryCode.localeCompare(b.countryCode));
  unlocated.sort((a, b) => a.countryCode.localeCompare(b.countryCode));

  const groups = countries.slice(0, 3);
  const others = countries.slice(3);
  if (others.length) groups.push({
    countryCode: 'other', name: 'Other countries', children: others, ...ingressTotal(others),
  });
  if (unlocated.length) groups.push({
    countryCode: 'unlocated', name: 'No location', children: unlocated, ...ingressTotal(unlocated),
  });
  return { ...gateway, groups, ...ingressTotal(groups) };
}

function trafficData(snapshot) {
  const gateways = snapshot.gatewayIngress.map(groupIngress);
  const gatewayIds = new Set(gateways.map(gateway => gateway.nodeId));
  const byId = new Map(snapshot.nodes.map(node => [node.nodeId, node.name || node.nodeId]));
  const links = snapshot.links.filter(link => Object.hasOwn(protocols, link.protocol) && hasTraffic(link.ratePerMinute));
  for (const { fromNodeId, toNodeId } of links) {
    if (!byId.has(fromNodeId)) byId.set(fromNodeId, fromNodeId);
    if (!byId.has(toNodeId)) byId.set(toNodeId, toNodeId);
  }
  for (const { nodeId } of gateways) if (!byId.has(nodeId)) byId.set(nodeId, nodeId);

  const nodes = Array.from(byId, ([id, name]) => ({ key: nodeKey(id), name, gateway: gatewayIds.has(id) }))
    .sort((a, b) => a.name.localeCompare(b.name) || a.key.localeCompare(b.key));
  const routes = links.map(link => ({
    ...link,
    key: JSON.stringify([link.protocol, link.fromNodeId, link.toNodeId]),
    from: nodeKey(link.fromNodeId), to: nodeKey(link.toNodeId),
    fromName: byId.get(link.fromNodeId), toName: byId.get(link.toNodeId),
  }));
  const sources = [];
  for (const gateway of gateways) {
    for (const group of gateway.groups) {
      if (!hasTraffic(group.requestsPerMinute) && !hasTraffic(group.uniqueIps)) continue;
      const key = sourceKey(gateway.nodeId, group.countryCode);
      sources.push({ key, name: group.name, external: true, value: count(group.uniqueIps) + ' IP' });
      if (hasTraffic(group.requestsPerMinute)) routes.push({
        key, protocol: 'HTTP', from: key, to: nodeKey(gateway.nodeId),
        fromName: group.name, toName: byId.get(gateway.nodeId), ratePerMinute: group.requestsPerMinute,
      });
    }
  }

  const peaks = new Map(protocolNames.map(protocol => [protocol, 0]));
  for (const route of routes) peaks.set(route.protocol, Math.max(peaks.get(route.protocol), route.ratePerMinute));
  for (const route of routes) route.weight = Math.log1p(route.ratePerMinute) / Math.log1p(peaks.get(route.protocol));
  return { nodes, sources, routes, gateways, byId };
}

function layoutMap(data, showIngress, width) {
  const points = new Map();

  function place(items, y, limit, rowHeight) {
    const columns = Math.min(limit, Math.floor((width - 32) / 120));
    for (let offset = 0; offset < items.length; offset += columns) {
      const row = items.slice(offset, offset + columns);
      const span = Math.min(174, (width - 38) / row.length);
      row.forEach((item, index) => points.set(item.key, {
        ...item,
        x: width / 2 + (index - (row.length - 1) / 2) * span,
        y,
        width: Math.min(136, span - 16),
        height: item.external ? 44 : 40,
      }));
      y += rowHeight;
    }
    return y;
  }

  const sources = showIngress ? data.sources : [];
  const clusterTop = sources.length ? place(sources, 61, 6, 62) - 20 : 12;
  const peersTop = place(data.nodes.filter(node => node.gateway), clusterTop + 74, 4, 85);
  const end = place(data.nodes.filter(node => !node.gateway), peersTop, 4, 85);
  return {
    points, clusterTop, hasSources: sources.length > 0,
    height: Math.max(clusterTop + 280, end - 18),
  };
}

function anchor(box, toward) {
  const dx = toward.x - box.x;
  const dy = toward.y - box.y;
  const scale = Math.max(Math.abs(dx) / (box.width / 2 + 4), Math.abs(dy) / (box.height / 2 + 4));
  return [box.x + dx / scale, box.y + dy / scale];
}

function routePath(from, to, protocol) {
  const bend = protocols[protocol].bend;
  if (from === to) {
    const top = from.y - from.height / 2 - 4;
    const height = 18 + bend / 2;
    return 'M ' + (from.x + 25) + ' ' + top + ' C ' + (from.x + height) + ' ' + (top - height) +
      ' ' + (from.x - height) + ' ' + (top - height) + ' ' + (from.x - 25) + ' ' + top;
  }
  const dx = to.x - from.x;
  const dy = to.y - from.y;
  const distance = Math.hypot(dx, dy);
  const curve = Math.min(bend, distance * .36);
  const control = {
    x: (from.x + to.x) / 2 - dy * curve / distance,
    y: (from.y + to.y) / 2 + dx * curve / distance,
  };
  return 'M ' + anchor(from, control).join(' ') + ' Q ' + control.x + ' ' + control.y + ' ' +
    anchor(to, control).join(' ');
}

function mapNode(node) {
  const title = node.value ? node.name + ' · ' + node.value : node.name;
  const name = node.name.length > 18 ? node.name.slice(0, 17) + '…' : node.name;
  const sublabel = node.value || (node.gateway ? 'Gateway' : null);
  return ui('g', { key: node.key, class: ['traffic-node', { 'traffic-source': node.external, 'traffic-gateway': node.gateway }] }, [
    ui('title', title),
    ui('rect', { x: node.x - node.width / 2, y: node.y - node.height / 2, width: node.width, height: node.height, rx: 8 }),
    ui('text', { x: node.x, y: node.y + (sublabel ? -1 : 4), 'text-anchor': 'middle' }, name),
    sublabel && ui('text', { class: 'traffic-node-label', x: node.x, y: node.y + 13, 'text-anchor': 'middle' }, sublabel),
  ]);
}

function mapEdge(route, from, to, animate) {
  const d = routePath(from, to, route.protocol);
  const width = 1 + 1.9 * route.weight;
  const opacity = .48 + .5 * route.weight;
  return ui('g', { key: route.key, 'data-protocol': route.protocol }, [
    ui('title', route.fromName + ' → ' + route.toName + ' · ' + protocols[route.protocol].label + ' · ' + rate(route)),
    ui('path', { class: 'traffic-halo', d, 'stroke-width': width + 3, opacity: .28 * route.weight }),
    ui('path', {
      class: 'traffic-edge', d, 'stroke-width': width, opacity,
      'marker-end': 'url(#traffic-arrow-' + route.protocol + ')',
    }),
    animate && ui('circle', { class: 'traffic-packet', r: 1.7 + route.weight }, [
      ui('animateMotion', { path: d, dur: (4.5 - 3 * route.weight) + 's', repeatCount: 'indefinite' }),
    ]),
  ]);
}

function trafficMap(data, routes, showIngress, width, animate) {
  const { points, clusterTop, hasSources, height } = layoutMap(data, showIngress, width);
  const animated = new Set(animate ? routes.slice().sort((a, b) => b.weight - a.weight).slice(0, 48).map(route => route.key) : []);
  return ui('svg', {
    class: 'traffic-map', width, height, viewBox: '0 0 ' + width + ' ' + height,
    role: 'img', 'aria-label': 'Cluster traffic map with directed protocol links',
  }, [
    ui('defs', protocolNames.map(protocol => ui('marker', {
      key: protocol, id: 'traffic-arrow-' + protocol, viewBox: '0 0 9 8', markerWidth: 9, markerHeight: 8,
      markerUnits: 'userSpaceOnUse', refX: 8, refY: 4, orient: 'auto', 'data-protocol': protocol,
    }, [ui('path', { class: 'traffic-arrow', d: 'M 0 0 L 9 4 L 0 8 Z' })]))),
    ui('rect', { class: 'traffic-cluster', x: 12, y: clusterTop, width: width - 24, height: height - clusterTop - 12, rx: 12 }),
    ...routes.map(route => mapEdge(route, points.get(route.from), points.get(route.to), animated.has(route.key))),
    hasSources && ui('text', { class: 'traffic-zone', x: 23, y: 24 }, 'External sources'),
    ui('text', { class: 'traffic-zone', x: 26, y: clusterTop + 24 },
      'Cluster · ' + count(data.nodes.length) + (data.nodes.length === 1 ? ' node' : ' nodes')),
    ...Array.from(points.values(), mapNode),
  ]);
}

function ingressDetails(gateway, names) {
  function groupRow(group, nested = false) {
    return ui('tr', { key: group.countryCode, class: { 'traffic-ingress-child': nested } }, [
      ui('th', { scope: 'row' }, group.name),
      ui('td', count(group.uniqueIps)),
      ui('td', measurement(group.requestsPerMinute, '')),
    ]);
  }

  const totals = gateway.groups.length ? ' · ' + count(gateway.uniqueIps) + ' unique IPs · ' +
    measurement(gateway.requestsPerMinute, protocols.HTTP.unit) : '';
  return ui('details', { key: gateway.nodeId, class: 'data-panel traffic-ingress' }, [
    ui('summary', [
      ui('strong', names.get(gateway.nodeId)),
      ui('span', 'Gateway HTTP ingress' + totals),
    ]),
    gateway.truncated && ui('p', { class: 'data-notice data-warning' },
      'Some source groups were omitted. Totals cover the reported groups.'),
    gateway.groups.length ? tablePanel('Gateway HTTP ingress table', ui('table', { class: 'resource-table' }, [
      ui('caption', { class: 'screen-reader-only' }, 'Gateway HTTP ingress sources'),
      ui('thead', ui('tr', ['Source group', 'Unique IPs', 'Requests/min'].map(label => ui('th', { scope: 'col' }, label)))),
      ui('tbody', gateway.groups.flatMap(group => [groupRow(group), ...(group.children ?? []).map(child => groupRow(child, true))])),
    ])) : ui('p', { class: 'data-empty' }, 'No ingress source groups were reported.'),
  ]);
}

function routesList(routes) {
  return ui('ul', { class: 'traffic-routes' }, routes.map(route => ui('li', { key: route.key, 'data-protocol': route.protocol }, [
    ui('span', { class: 'traffic-swatch', 'aria-hidden': 'true' }),
    ui('span', protocols[route.protocol].label),
    ui('span', route.fromName + ' → ' + route.toName),
    ui('span', { class: 'traffic-rate' }, rate(route)),
  ])));
}

const TrafficLiveView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const snapshot = cell(null);
    const data = selectValue(() => snapshot.value && trafficData(snapshot.value));
    const loading = cell(false);
    const error = cell('');
    const filter = cell('all');
    const paused = cell(false);
    const preferences = matchMedia('(prefers-reduced-motion: reduce)');
    const reducedMotion = cell(preferences.matches);
    const visible = cell(!document.hidden);
    const viewport = cell(null);
    const width = cell(minMapWidth);
    let poll;

    const visibleRoutes = selectValue(() => (data.value?.routes ?? []).filter(route =>
      filter.value === 'all' || route.protocol === filter.value).sort((a, b) =>
      protocolNames.indexOf(a.protocol) - protocolNames.indexOf(b.protocol) || b.ratePerMinute - a.ratePerMinute));
    const showIngress = selectValue(() => filter.value === 'all' || filter.value === 'HTTP');

    async function refresh() {
      if (loading.value || signal.aborted) return;
      clearTimeout(poll);
      loading.value = true;
      try {
        const response = await get('traffic/snapshot');
        if (!signal.aborted) {
          snapshot.value = response;
          error.value = '';
        }
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) {
          error.value = snapshot.value ? 'Could not refresh traffic. Showing the last observation.' : 'Could not load traffic. Try refreshing.';
        }
      } finally {
        if (!signal.aborted) {
          loading.value = false;
          if (visible.value) poll = setTimeout(refresh, pollInterval);
        }
      }
    }

    function visibilityChanged() {
      visible.value = !document.hidden;
      if (visible.value) refresh();
      else clearTimeout(poll);
    }

    const motionChanged = event => { reducedMotion.value = event.matches; };
    onChangeOf(viewport, (element, _, onCleanup) => {
      if (!element) return;
      const measure = () => { width.value = Math.max(minMapWidth, element.clientWidth); };
      const observer = new ResizeObserver(measure);
      observer.observe(element);
      measure();
      onCleanup(() => observer.disconnect());
    }, { flush: 'post' });
    whenMounted(() => {
      document.addEventListener('visibilitychange', visibilityChanged);
      preferences.addEventListener('change', motionChanged);
      refresh();
    });
    whenRemoved(() => {
      clearTimeout(poll);
      document.removeEventListener('visibilitychange', visibilityChanged);
      preferences.removeEventListener('change', motionChanged);
    });

    return () => {
      const current = snapshot.value;
      const map = data.value;
      const routes = visibleRoutes.value;
      const featured = protocolNames.flatMap(protocol => routes.find(route => route.protocol === protocol) ?? []);
      const time = typeof current?.capturedAt === 'string' ? Date.parse(current.capturedAt) : current?.capturedAt;
      const seconds = current?.windowSeconds;
      return ui('div', { class: 'data-page traffic-page' }, [
        actionBar(Number.isFinite(time) && [
          observation(time, 'Last observed'),
          Number.isFinite(seconds) && ui('p', { class: 'observation' },
            'Window: ' + (seconds % 60 === 0 ? measurement(seconds / 60, ' min') : measurement(seconds, ' s'))),
        ], [
          props.renderModes?.(),
          action('Refresh traffic', 'Refreshing…', loading.value, refresh, true),
        ]),
        errorMessage(error.value),
        current?.partial && ui('p', { class: 'data-notice data-warning', role: 'status' },
          'Partial observation. Some traffic data is unavailable or incomplete.'),
        !current && loading.value && ui('p', { class: 'data-empty', role: 'status' }, 'Loading traffic…'),
        map && ui('section', { class: 'data-panel traffic-board', 'aria-labelledby': 'traffic-map-heading' }, [
          ui('div', { class: 'traffic-tools' }, [
            ui('h2', { id: 'traffic-map-heading' }, 'Cluster map'),
            ui('div', { class: 'traffic-controls' }, [
              ui('div', { class: 'traffic-filters', role: 'group', 'aria-label': 'Traffic protocol' },
                ['all', ...protocolNames].map(protocol => ui('button', {
                  key: protocol, type: 'button', class: 'data-button', 'data-protocol': protocol,
                  'aria-pressed': filter.value === protocol, onClick: () => { filter.value = protocol; },
                }, [
                  protocol !== 'all' && ui('span', { class: 'traffic-swatch', 'aria-hidden': 'true' }),
                  protocols[protocol]?.label ?? 'All',
                ]))),
              ui('button', {
                type: 'button', class: 'data-button', disabled: reducedMotion.value,
                onClick: () => { paused.value = !paused.value; },
              }, reducedMotion.value ? 'Motion reduced' : paused.value ? 'Resume animation' : 'Pause animation'),
            ]),
          ]),
          map.nodes.length ? ui('div', {
            bind: viewport, class: 'traffic-viewport', role: 'region', tabindex: '0', 'aria-label': 'Scrollable cluster map',
          }, [trafficMap(map, routes, showIngress.value, width.value, visible.value && !paused.value && !reducedMotion.value)])
            : ui('p', { class: 'data-empty' }, 'No nodes were reported.'),
          featured.length ? ui('div', { class: 'traffic-featured' }, [
            ui('h3', 'Busiest route by protocol'),
            routesList(featured),
            routes.length > featured.length && ui('details', { class: 'traffic-all-routes' }, [
              ui('summary', 'All observed routes (' + count(routes.length) + ')'),
              routesList(routes),
            ]),
          ]) : ui('p', { class: 'data-empty' }, current.partial
            ? 'No traffic was reported for this selection.' : 'No traffic was observed for this selection.'),
        ]),
        showIngress.value && map?.gateways.map(gateway => ingressDetails(gateway, map.byId)),
      ]);
    };
  },
};

export const TrafficView = {
  initialize(_, { emit }) {
    const view = cell('Live');
    const historyView = cell('Traffic counts');
    const activeMode = cell(null);
    const onUnauthorized = () => emit('unauthorized');
    function modes() {
      const primary = ui('div', { class: 'traffic-filters', role: 'group', 'aria-label': 'Traffic view' },
        ['Live', 'History'].map(name => ui('button', {
          key: name, type: 'button', class: 'data-button', 'aria-pressed': view.value === name,
          bind: view.value === name ? activeMode : null,
          onClick: () => {
            if (name === view.value) return;
            view.value = name;
            afterUpdate(() => activeMode.value?.focus({ preventScroll: true }));
          },
        }, name)));
      return [primary, view.value === 'History' && ui('div', { class: 'traffic-filters', role: 'group', 'aria-label': 'Traffic history view' },
        ['Traffic counts', 'Performance'].map(name => ui('button', { key: name, type: 'button', class: 'data-button',
          'aria-pressed': historyView.value === name, onClick: () => { historyView.value = name; } }, name)))];
    }
    return () => ui(view.value === 'Live' ? TrafficLiveView : historyView.value === 'Performance' ? PerformanceHistoryView : TrafficHistoryView,
      { onUnauthorized, renderModes: modes });
  },
};
