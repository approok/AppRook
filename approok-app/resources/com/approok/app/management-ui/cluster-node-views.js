import { cell, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import {
  action, actionBar, errorMessage, nodeHref, nodeName, observation, properties, socketAddress, stateBadge,
  useManagementData,
} from './management-view.js';
const statuses = {
  local: ['Local', 'local'],
  connected: ['Connected', 'good'],
  disconnected: ['Disconnected', 'danger'],
  healthy: ['Healthy', 'good'],
  timeout: ['Timed out', 'warning'],
  unavailable: ['Unavailable', 'danger'],
  unreported: ['No link reported', 'neutral'],
};

function badge(status) {
  return stateBadge(...statusInfo(status));
}

const statusInfo = status => statuses[status] ?? ['Unknown', 'neutral'];

function httpEndpoint(endpoint) {
  return endpoint?.host
    ? (endpoint.tls ? 'https://' : 'http://') + socketAddress(endpoint) + (endpoint.rootPath || '/')
    : '—';
}

export const TopologyAtlas = {
  initialize(props) {
    const map = cell(null);
    const selectedId = cell(null);
    const lines = cell([]);
    let observer;

    const local = selectValue(() => props.topology.nodes.find(node => node.nodeId === props.topology.localNodeId));
    const peers = selectValue(() => props.topology.nodes.filter(node => node.nodeId !== props.topology.localNodeId));
    const connections = selectValue(() => new Map(props.topology.links
      .filter(link => link.fromNodeId === props.topology.localNodeId)
      .map(link => [link.toNodeId, link.state])));
    const stateOf = node => node.nodeId === props.topology.localNodeId ? 'local'
      : connections.value.get(node.nodeId) ?? 'unreported';
    const connectedPeers = selectValue(() => peers.value.filter(node => stateOf(node) === 'connected').length);
    const selected = selectValue(() => props.topology.nodes.find(node => node.nodeId === selectedId.value)
      ?? local.value ?? peers.value[0]);

    function positionLines() {
      const surface = map.value;
      if (!surface) return;

      const bounds = surface.getBoundingClientRect();
      const centers = new Map(Array.from(surface.querySelectorAll('[data-atlas-node]'), element => {
        const rect = element.getBoundingClientRect();
        return [element.dataset.atlasNode, {
          x: rect.left - bounds.left - surface.clientLeft + rect.width / 2,
          y: rect.top - bounds.top - surface.clientTop + rect.height / 2,
        }];
      }));
      const hub = centers.get(props.topology.localNodeId);
      lines.value = hub ? peers.value.flatMap(node => {
        const end = centers.get(node.nodeId);
        const state = connections.value.get(node.nodeId);
        if (!end || !state) return [];
        const dx = end.x - hub.x;
        const dy = end.y - hub.y;
        return [{
          nodeId: node.nodeId,
          state,
          style: {
            left: hub.x + 'px',
            top: hub.y + 'px',
            width: Math.hypot(dx, dy) + 'px',
            transform: 'rotate(' + Math.atan2(dy, dx) + 'rad)',
          },
        }];
      }) : [];
    }

    whenMounted(() => {
      positionLines();
      observer = new ResizeObserver(positionLines);
      observer.observe(map.value);
    });
    whenRemoved(() => observer?.disconnect());
    onChangeOf(() => props.topology, () => {
      selectedId.value = selected.value?.nodeId ?? null;
      positionLines();
    }, { flush: 'post' });

    function nodeButton(node) {
      const state = stateOf(node);
      const name = nodeName(node);
      return ui('button', {
        key: node.nodeId,
        type: 'button',
        class: ['atlas-node', 'atlas-' + state],
        'data-atlas-node': node.nodeId,
        'aria-pressed': node.nodeId === selected.value?.nodeId,
        'aria-label': [name, node.role, statuses[state]?.[0]].filter(Boolean).join(', '),
        onClick: () => { selectedId.value = node.nodeId; },
      }, [
        ui('span', { class: 'atlas-symbol', 'aria-hidden': 'true' }),
        ui('span', { class: 'atlas-node-name' }, name),
      ]);
    }

    function inspector() {
      const node = selected.value;
      if (!node) return null;
      const state = stateOf(node);
      const fields = [['Role', node.role], ['Connection', badge(state)]];
      if (state === 'local') fields.push(['Connected peers', String(connectedPeers.value)]);
      else if (local.value && connections.value.has(node.nodeId)) fields.push(['Observed from', nodeName(local.value)]);
      if (node.httpEndpoint?.host) fields.push(['HTTP endpoint', httpEndpoint(node.httpEndpoint)]);
      return ui('aside', { class: 'atlas-inspector data-panel', 'aria-label': 'Selected node', 'aria-live': 'polite' }, [
        ui('div', [
          ui('p', { class: 'node-role' }, state === 'local' ? 'Management node' : 'Peer node'),
          ui('h3', nodeName(node)),
        ]),
        properties(fields),
        ui('a', { class: 'atlas-details-link', href: nodeHref(node.nodeId) }, 'Open node details'),
      ]);
    }

    return () => ui('section', { class: 'cluster-atlas', 'aria-labelledby': 'cluster-name' }, [
      ui('div', { class: 'atlas-overview' }, [
        ui('h2', { id: 'cluster-name' }, props.topology.clusterName || 'Cluster topology'),
        properties([
          ['Mode', props.topology.mode === 'standalone' ? 'Standalone' : 'Clustered'],
          ['Discovery', props.topology.discoveryType],
          ['Members', String(props.topology.nodes.length)],
          ['Connected peers', String(connectedPeers.value)],
        ]),
      ]),
      ui('div', { class: 'atlas-layout' }, [
        ui('div', { class: 'atlas-figure' }, [
          ui('div', {
            bind: map,
            class: ['atlas-map', { 'atlas-single': !peers.value.length }],
            role: 'group',
            'aria-label': 'Observed topology',
          }, [
            ui('div', { class: 'atlas-lines', 'aria-hidden': 'true' }, lines.value.map(line => ui('span', {
              key: line.nodeId,
              class: ['atlas-line', 'atlas-' + line.state, { 'is-selected': line.nodeId === selected.value?.nodeId }],
              style: line.style,
            }))),
            local.value && ui('div', { class: 'atlas-hub' }, nodeButton(local.value)),
            ui('div', { class: 'atlas-bank atlas-left' }, peers.value.filter((_, index) => index % 2 === 0).map(nodeButton)),
            ui('div', { class: 'atlas-bank atlas-right' }, peers.value.filter((_, index) => index % 2 === 1).map(nodeButton)),
          ]),
          peers.value.length ? ui('ul', { class: 'atlas-legend', 'aria-label': 'Connection states' },
            [...new Set(peers.value.map(stateOf))].map(state => ui('li', { key: state }, [
              ui('span', { class: ['atlas-legend-mark', 'atlas-' + state], 'aria-hidden': 'true' }),
              statuses[state]?.[0] ?? 'Unknown',
            ])),
          ) : ui('p', { class: 'data-empty' }, 'No peer nodes observed.'),
        ]),
        inspector(),
      ]),
    ]);
  },
};

export const ClustersView = {
  initialize(_, { emit }) {
    const { get, signal } = useManagementData(emit);
    const snapshot = cell(null);
    const loading = cell(false);
    const error = cell('');

    async function refresh() {
      loading.value = true;
      error.value = '';
      try {
        snapshot.value = await get('cluster/topology');
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) error.value = 'Could not load cluster topology. Try refreshing.';
      } finally {
        loading.value = false;
      }
    }
    whenMounted(refresh);

    return () => ui('div', { class: 'data-page' }, [
      actionBar(observation(snapshot.value?.observedAt, 'Last observed'), [
        action('Refresh topology', 'Refreshing…', loading.value, refresh, true),
      ]),
      errorMessage(error.value),
      error.value && snapshot.value && ui('p', { class: 'data-empty' }, 'Showing the previous observation.'),
      snapshot.value ? ui(TopologyAtlas, { topology: snapshot.value })
        : loading.value && ui('p', { class: 'data-empty', role: 'status' }, 'Loading topology…'),
    ]);
  },
};
