import { cell, ui, whenMounted } from './management-dom.js';
import { actionLink, count, errorMessage, measurement, properties, stateBadge, timelineRefreshControl,
  timestamp, useManagementData } from './management-view.js';
import { timelineGraph, timelineWindowSlider, useDetailTimeline } from './detail-timeline-view.js';

const incoming = ['receivedQos0', 'receivedQos1'];
const outgoing = ['writtenQos0', 'writtenQos1'];
const trafficKeys = [...incoming, ...outgoing];
const gauges = { connected: 'Connected clients', offline: 'Offline sessions', pending: 'Pending QoS 1', droppedQos0: 'Fan-out drops · QoS 0' };
const scopes = [['all', 'All QoS'], ['0', 'QoS 0'], ['1', 'QoS 1']];
const asRate = value => measurement(value, '/s');
const brokerHref = id => '#mqtt-brokers?id=' + encodeURIComponent(id);

function combine(values) {
  return values.length && values.every(Number.isFinite) ? values.reduce((sum, value) => sum + value, 0) : null;
}

function trafficRates(previous, sample, interval) {
  const elapsedMs = sample?.observedAt - previous?.observedAt;
  if (!(elapsedMs > 0 && elapsedMs <= 3 * interval)) return {};
  return Object.fromEntries(trafficKeys.flatMap(key => {
    const delta = sample[key] - previous[key];
    return Number.isFinite(delta) && delta >= 0 ? [[key, delta * 1000 / elapsedMs]] : [];
  }));
}

function rateFor(rates, keys, qos = 'all') {
  if (!rates) return null;
  return combine(qos === 'all' ? keys.map(key => rates[key]) : [rates[keys[Number(qos)]]]);
}

function brokerStatus(broker) {
  if (!broker.sample) return stateBadge(broker.issue === 'timeout' ? 'Timed out' : 'Unavailable', 'warning');
  return broker.sample.accepting ? stateBadge('Listening', 'good') : stateBadge('Unavailable', 'warning');
}

function storeName(store) {
  return store === 'journal' ? 'Journal' : store === 'memory' ? 'Memory' : '—';
}

function sessionTable(sample) {
  return ui('section', { class: 'mqtt-session-list', 'aria-label': 'Client sessions' }, [
    ui('h3', 'Client sessions'),
    sample.sessions.length === 0 && ui('p', { class: 'data-empty' }, 'No sessions observed.'),
    sample.sessions.length > 0 && ui('ul', { class: 'mqtt-sessions' }, sample.sessions.map(session => ui('li', [
      ui('strong', session.clientId),
      ui('span', { class: 'observation' }, (session.connected ? 'Connected' : 'Offline') + ' · ' +
        (session.persistent ? 'Persistent' : 'Clean session')),
      ui('span', { class: 'observation' }, count(session.pending) + ' pending'),
    ]))),
    sample.sessionCount > sample.sessions.length && ui('p', { class: 'observation' },
      'Showing a sample of ' + count(sample.sessions.length) + ' of ' + count(sample.sessionCount) + ' sessions.'),
  ]);
}

export const MqttView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const report = cell(null);
    const frames = cell([]);
    const error = cell('');
    const scope = cell('');
    const graphMetric = cell('traffic');
    const qos = cell('all');
    const flowBroker = cell('');
    const interval = () => Math.max(2000, report.value?.refreshIntervalMs ?? 5000);
    const timeline = useDetailTimeline(signal, load, interval);

    async function load(requestSignal, range) {
      try {
        const next = await get('mqtt/brokers', requestSignal);
        if (requestSignal.aborted) return false;
        const previous = new Map(report.value?.brokers.map(broker => [broker.nodeId, broker.sample]));
        report.value = next;
        const rates = new Map(next.brokers.filter(broker => broker.sample).map(broker =>
          [broker.nodeId, trafficRates(previous.get(broker.nodeId), broker.sample, interval())]));
        const frame = {
          at: range.toMs,
          rates,
          pending: new Map(next.brokers.filter(broker => broker.sample).map(broker => [broker.nodeId, broker.sample.pending])),
        };
        frames.value = [...frames.value.filter(old => old.at >= frame.at - 3_600_000 && old.at < frame.at), frame].slice(-1801);
        error.value = '';
      } catch (failure) {
        if (!requestSignal.aborted && failure.status !== 401) error.value = 'Could not refresh MQTT broker observations.';
        return false;
      }
    }
    whenMounted(timeline.refresh.refresh);

    function overview(brokers) {
      const selected = scope.value ? brokers.filter(broker => broker.nodeId === scope.value) : brokers;
      const observed = selected.flatMap(broker => broker.sample ? [broker.sample] : []);
      const range = timeline.applied.value;
      const pending = graphMetric.value === 'backlog';
      const points = reader => frames.value.filter(frame => range && frame.at >= range.fromMs && frame.at <= range.toMs)
        .map(frame => ({ at: frame.at, value: combine(selected.map(broker => reader(frame, broker.nodeId))) }));
      const graph = pending ? [{ label: 'Pending QoS 1', color: '#186390',
        points: points((frame, id) => frame.pending.get(id)) }] : [
        { label: 'PUBLISH received', color: '#1767c4', points: points((frame, id) => rateFor(frame.rates.get(id), incoming)) },
        { label: 'PUBLISH written', color: '#087966', points: points((frame, id) => rateFor(frame.rates.get(id), outgoing)) },
      ];
      return [
        ui('div', { class: 'data-toolbar' }, [
          ui('label', { class: 'history-field' }, [ui('span', 'Broker'), ui('select', {
            value: scope.value, onChange: event => { scope.value = event.target.value; },
          }, [ui('option', { value: '' }, 'All brokers'), ...brokers.map(broker =>
            ui('option', { key: broker.nodeId, value: broker.nodeId }, broker.name)),
          scope.value && selected.length === 0 && ui('option', { value: scope.value }, 'Unavailable broker')])]),
          selected.length !== observed.length && ui('span', { class: 'observation' }, 'Totals cover observed brokers.'),
        ]),
        ui('dl', { class: 'mqtt-summary' }, Object.entries(gauges).map(([key, label]) => ui('div', { key, class: 'data-panel' }, [
          ui('dt', label), ui('dd', count(combine(observed.map(sample => sample[key])))),
          key === 'droppedQos0' && ui('span', { class: 'observation' }, 'Since broker startup'),
        ]))),
        ui('div', { class: 'mqtt-overview' }, [
          ui('section', { class: 'data-panel mqtt-panel', 'aria-label': 'MQTT broker timeline' }, [
            ui('div', { class: 'node-timeline-ranges', role: 'group', 'aria-label': 'Timeline metric' },
              [['traffic', 'Message flow'], ['backlog', 'QoS 1 backlog']].map(([key, label]) =>
                ui('button', { key, type: 'button', class: 'data-button', 'aria-pressed': graphMetric.value === key,
                  onClick: () => { graphMetric.value = key; } }, label))),
            timelineGraph({ title: pending ? 'QoS 1 backlog' : 'Broker timeline', range, series: graph,
              format: pending ? count : asRate, hint: 'Samples collected while MQTT is open.' }),
            timelineWindowSlider(timeline, 'mqtt-chart-window'),
          ]),
          ui('section', { class: 'data-panel mqtt-panel', 'aria-label': 'Broker status' }, [
            ui('h3', 'Broker status'),
            ...selected.map(broker => ui('div', { key: broker.nodeId, class: 'mqtt-status-row' }, [
              ui('a', { href: brokerHref(broker.nodeId) }, broker.name), brokerStatus(broker),
              broker.sample && ui('span', { class: 'observation' }, storeName(broker.sample.store) +
                ' · ' + count(broker.sample.pending) + ' pending'),
            ])),
          ]),
        ]),
      ];
    }

    function inventory(brokers) {
      const broker = props.brokerId ? brokers.find(item => item.nodeId === props.brokerId) : brokers[0];
      const sample = broker?.sample;
      return ui('div', { class: 'mqtt-broker-layout' }, [
        ui('div', { class: 'mqtt-broker-cards', 'aria-label': 'Broker inventory' }, brokers.map(item =>
          ui('a', { key: item.nodeId, class: 'data-panel mqtt-card', href: brokerHref(item.nodeId),
            'aria-current': item === broker ? 'page' : null }, [
            ui('strong', item.name), brokerStatus(item),
            item.sample && ui('span', { class: 'observation' }, storeName(item.sample.store) + ' · ' +
              count(item.sample.connected) + ' connected · ' + count(item.sample.pending) + ' pending'),
          ]))),
        ui('section', { class: 'data-panel mqtt-panel', 'aria-label': 'Broker details' }, [
          ui('div', { class: 'node-section-heading' }, [ui('h3', broker?.name ?? 'Broker details'), broker && brokerStatus(broker)]),
          sample ? [
            properties([['Session storage', storeName(sample.store)], ['Offline sessions', count(sample.offline)],
              ['Pending QoS 1', count(sample.pending)], ['Admission buffer rejects', count(sample.rejectedPackets)],
              ['Last observed', timestamp(sample.observedAt)]]),
            ui('h3', 'Listeners'),
            ui('ul', { class: 'mqtt-listeners' }, sample.listeners.map(listener =>
              ui('li', [listener.tls ? 'TLS' : 'TCP', ' · ', listener.host.includes(':') ? '[' + listener.host + ']' : listener.host, ':', listener.port]))),
            sample.listenerCount > sample.listeners.length && ui('p', { class: 'observation' },
              'Showing ' + count(sample.listeners.length) + ' of ' + count(sample.listenerCount) + ' listeners.'),
            ui('div', { class: 'mqtt-buffer' }, [
              ui('span', { class: 'observation' }, 'QoS 1 buffer · ' + count(sample.inflightBytes) + ' / ' + count(sample.maxInflightBytes) + ' bytes'),
              ui('progress', { 'aria-label': 'QoS 1 buffer bytes', value: sample.inflightBytes, max: sample.maxInflightBytes }),
            ]),
            sessionTable(sample),
          ] : ui('p', { class: 'data-empty' }, 'No current observation for this broker.'),
        ]),
      ]);
    }

    function messageFlow(brokers) {
      const rates = frames.value.at(-1)?.rates;
      const selected = brokers.find(broker => broker.nodeId === flowBroker.value) ?? brokers[0];
      const edge = (value, direction) => ui('div', { class: ['mqtt-edge', direction],
        style: { '--mqtt-weight': (2 + Math.min(5, Math.sqrt(value ?? 0) / 4)) + 'px' } },
      ui('span', { class: 'observation' }, asRate(value)));
      return ui('section', { class: 'data-panel mqtt-panel', 'aria-label': 'MQTT flow map' }, [
        ui('div', { class: 'node-timeline-ranges', role: 'group', 'aria-label': 'Quality of service' }, scopes.map(([key, label]) =>
          ui('button', { key, type: 'button', class: 'data-button', 'aria-pressed': qos.value === key,
            onClick: () => { qos.value = key; } }, label))),
        ui('div', { class: 'mqtt-flow' }, brokers.map(broker => {
          const rate = rates?.get(broker.nodeId);
          return ui('div', { key: broker.nodeId, class: 'mqtt-flow-row' }, [
            ui('div', { class: 'mqtt-flow-node' }, 'Publishers'),
            edge(rateFor(rate, incoming, qos.value), 'mqtt-ingress'),
            ui('button', { type: 'button', class: 'data-button mqtt-flow-node', 'aria-pressed': selected === broker,
              onClick: () => { flowBroker.value = broker.nodeId; } }, broker.name),
            edge(rateFor(rate, outgoing, qos.value), 'mqtt-egress'),
            ui('div', { class: 'mqtt-flow-node' }, 'Subscribers'),
          ]);
        })),
        selected && ui('div', { class: 'data-toolbar' }, [
          ui('div', [ui('strong', selected.name), ' ', brokerStatus(selected)]),
          actionLink(brokerHref(selected.nodeId), 'Inspect broker'),
        ]),
      ]);
    }

    return () => {
      const snapshot = report.value;
      const brokers = snapshot?.brokers ?? [];
      return ui('div', { class: 'data-page mqtt-page' }, [
        ui('div', { class: 'data-toolbar' }, [timelineRefreshControl(timeline.refresh, interval()),
          snapshot && ui('span', { class: 'observation' }, ['Last queried ', timestamp(snapshot.queriedAt)])]),
        errorMessage(error.value),
        snapshot?.truncated && ui('p', { class: 'data-notice', role: 'status' }, 'Showing the first 16 broker nodes.'),
        snapshot && brokers.length === 0 && ui('p', { class: 'data-empty' }, 'No MQTT brokers in the observed cluster.'),
        brokers.length > 0 && (props.view === 'mqtt-brokers' ? inventory(brokers)
          : props.view === 'mqtt-flow' ? messageFlow(brokers) : overview(brokers)),
      ]);
    };
  },
};
