import { afterUpdate, cell, ui, whenMounted, whenRemoved } from './management-dom.js';
import { action, actionBar, count, errorMessage, InventoryGrid, observation, percentageOf, properties, stateBadge,
  tablePanel, timestamp, useManagementData } from './management-view.js';
import { InfrastructureInstanceTimeline } from './infrastructure-history-view.js';

const states = {
  ready: ['Ready', 'good'], ok: ['Reporting', 'good'], partial: ['Partial', 'warning'],
  stale: ['Stale', 'warning'], unobserved: ['Never observed', 'neutral'], disabled: ['Disabled', 'neutral'],
  warming_up: ['Starting', 'neutral'], starting: ['Starting', 'neutral'], unavailable: ['Unavailable', 'danger'],
  stopped: ['Stopped', 'neutral'], poll_error: ['Poll failed', 'danger'], disk_error: ['Disk error', 'danger'],
  budget_rejected: ['Budget rejected', 'warning'],
};
const dropReasons = {
  queueRecords: 'Queue record limit', queueBytes: 'Queue byte limit', batchBytes: 'Batch byte limit',
  recordEncoding: 'Record encoding', batchEncoding: 'Batch encoding', submission: 'Local submission error',
};
const statusInfo = state => states[state] ?? ['Unknown', 'neutral'];
const showState = state => stateBadge(...statusInfo(state));
const flag = value => value ? 'Enabled' : 'Disabled';
const limit = value => value == null ? 'Unlimited' : bytes(value);

function bytes(value) {
  if (!Number.isFinite(value)) return '—';
  return count(value) + ' B';
}

function span(ms) {
  if (!Number.isFinite(ms)) return '—';
  if (ms < 1000) return count(ms) + ' ms';
  if (ms < 60000) return count(Math.floor(ms / 1000)) + ' s';
  if (ms < 3600000) return count(Math.floor(ms / 60000)) + ' min';
  if (ms < 86400000) return count(Math.floor(ms / 3600000)) + ' h';
  return count(Math.floor(ms / 86400000)) + ' d';
}

function lastSeen(value, now) {
  return Number.isFinite(value) ? [timestamp(value), ' · ', span(Math.max(0, now - value)), ' ago'] : 'Never observed';
}

function timeBounds(from, to) {
  return Number.isFinite(from) && Number.isFinite(to) ? [timestamp(from), ' → ', timestamp(to)] : 'No stored coverage';
}

function section(title, state, content) {
  return ui('section', { class: 'data-panel telemetry-health-panel' }, [
    ui('div', { class: 'detail-heading' }, [ui('h2', title), state && showState(state)]), content,
  ]);
}

function historyState(state, last, interval, now) {
  if (state !== 'ok') return state;
  if (!Number.isFinite(last)) return 'unobserved';
  return now - last > Math.max(2500, 3 * interval) ? 'stale' : state;
}

function services(data) {
  const { collector, trends, gatewayIp, resourceHistory, performance, infrastructureHistory, observedAt } = data;
  const performanceHistory = performance?.history;
  return ui('div', { class: 'telemetry-health-services' }, [
    section('Event collector', collector?.state ?? 'starting', collector ? properties([
      ['Last successful write', lastSeen(collector.lastStoredAt, observedAt)], ['Records in cache', count(collector.cachedRecords)],
      ['Successful writes', count(collector.storedRecords)], ['Invalid batches', count(collector.invalidBatches)],
      ['Expired on arrival', count(collector.expiredOnArrival)], ['Oversized on arrival', count(collector.oversizedOnArrival)],
      ['Age evictions', count(collector.ageEvictions)], ['Capacity evictions', count(collector.capacityEvictions)],
      ['Write failures', count(collector.writeFailures)], ['Retention failures', count(collector.retentionFailures)],
    ]) : ui('p', { class: 'data-empty' }, 'Collector initialization has not been observed.')),
    section('Traffic trends', trends ? historyState(trends.collection.state, trends.lastSuccessfulAt,
      data.configuration.trends.pollIntervalMs, observedAt) : 'disabled', trends && [
      properties([
        ['Last successful collection', lastSeen(trends.lastSuccessfulAt, observedAt)],
        ['Stored partition bounds', timeBounds(trends.storage.partitionFromMs, trends.storage.partitionToMs)],
        ['Committed bytes / disk limit', bytes(trends.storage.usedBytes) + ' / ' + bytes(trends.storage.limitBytes)],
        ['Partition data budget', bytes(trends.storage.partitionDataLimitBytes)],
        ['Late revisions rejected', count(trends.storage.lateRejected)], ['Budget revisions rejected', count(trends.storage.budgetRejected)],
        ['Disk failure attempts', count(trends.storage.ioFailures)], ['Unobserved in last poll', count(trends.collection.unobservedNodes.length)],
      ]),
      trends.storage.impactTrackingLimited && ui('p', { class: 'data-notice data-warning' }, 'Some affected trend intervals could not be tracked.'),
    ]),
    section('Gateway IP history', gatewayIp ? historyState(gatewayIp.state, gatewayIp.lastSuccessfulAt,
      data.configuration.gatewayIp.pollIntervalMs, observedAt) : 'disabled', gatewayIp && [
      properties([
        ['Last successful collection', lastSeen(gatewayIp.lastSuccessfulAt, observedAt)],
        ['Stored coverage bounds', timeBounds(gatewayIp.storage.coveredFromMs, gatewayIp.storage.coveredToMs)],
        ['Committed bytes / disk limit', bytes(gatewayIp.storage.usedBytes) + ' / ' + bytes(gatewayIp.storage.limitBytes)],
        ['Checkpoint budget', bytes(gatewayIp.storage.checkpointLimitBytes)],
        ['Gateways reported in last poll', count(gatewayIp.observedGateways) + ' / ' + count(gatewayIp.expectedGateways)],
        ['Budget rejection episodes', count(gatewayIp.budgetEpisodes)], ['Disk error episodes', count(gatewayIp.diskErrorEpisodes)],
      ]),
      ['disk_error', 'budget_rejected'].includes(gatewayIp.state) && ui('p', { class: 'data-notice data-warning' },
        'The collector has no confirmed list of affected Gateway IP periods.'),
    ]),
    section('Node resource history', resourceHistory ? historyState(resourceHistory.state, resourceHistory.lastSuccessfulAt,
      data.configuration.resourceHistory.pollIntervalMs, observedAt) : 'disabled', resourceHistory && properties([
      ['Last successful collection', lastSeen(resourceHistory.lastSuccessfulAt, observedAt)],
      ['Committed bytes / disk limit', bytes(resourceHistory.storage.usedBytes) + ' / ' + bytes(resourceHistory.storage.maxDiskBytes)],
      ['Retained series / limit', count(resourceHistory.storage.series) + ' / ' + count(resourceHistory.storage.maxSeries)],
      ['Budget rejection episodes', count(resourceHistory.budgetEpisodes)],
    ])),
    section('Traffic performance', performanceHistory ? historyState(performanceHistory.collection.state,
      performanceHistory.lastSuccessfulAt, data.configuration.performance.pollIntervalMs, observedAt) : 'disabled', performanceHistory && properties([
      ['Last successful collection', lastSeen(performanceHistory.lastSuccessfulAt, observedAt)],
      ['Retained series / limit', count(performance.series) + ' / ' + count(data.configuration.performance.maxSeries)],
      ['Committed bytes / disk limit', bytes(performanceHistory.storage.usedBytes) + ' / ' + bytes(performanceHistory.storage.limitBytes)],
      ['Late / budget rejections', count(performanceHistory.storage.lateRejected) + ' / ' + count(performanceHistory.storage.budgetRejected)],
      ['Disk failure attempts', count(performanceHistory.storage.ioFailures)],
    ])),
    section('Queue and cache history', infrastructureHistory ? historyState(infrastructureHistory.state,
      infrastructureHistory.lastStoredAt, data.configuration.infrastructureHistory.pollIntervalMs, observedAt) : 'disabled',
    infrastructureHistory && properties([
      ['Last successful collection', lastSeen(infrastructureHistory.lastStoredAt, observedAt)],
      ['Committed bytes / disk limit', bytes(infrastructureHistory.storage.usedBytes) + ' / ' + bytes(infrastructureHistory.storage.maxDiskBytes)],
      ['Retained series / limit', count(infrastructureHistory.storage.series) + ' / ' + count(infrastructureHistory.storage.maxSeries)],
      ['Budget rejection episodes', count(infrastructureHistory.budgetEpisodes)],
    ])),
  ]);
}

function managementConfig(settings, trendStorage) {
  const { health, events, trends, gatewayIp, resourceHistory, performance, infrastructureHistory } = settings;
  const entries = [
    ['Configuration schema', count(settings.schemaVersion)], ['Node health refresh', span(health.pollIntervalMs)],
    ['Node stale threshold', span(health.staleAfterMs)], ['Node inventory limit', count(health.maxNodes)],
    ['Event retention', span(events.retentionMs)], ['Event record limit', count(events.maxRecords)],
    ['Event byte limit', limit(events.maxBytes)], ['Latest query default / max', count(events.latestDefaultLimit) + ' / ' + count(events.latestMaxLimit)],
    ['Trend collection', flag(trends)], ['Gateway daily IP', flag(gatewayIp?.dailyEnabled)], ['Gateway monthly IP', flag(gatewayIp?.monthlyEnabled)],
  ];
  if (trends) entries.push(['Trend refresh', span(trends.pollIntervalMs)], ['Trend late window', span(trends.allowedLatenessSeconds * 1000)],
    ['Trend disk limit', bytes(trends.maxDiskBytes)], ['Trend query buckets / points', count(trends.maxQueryBuckets) + ' / ' + count(trends.maxQueryPoints)]);
  if (gatewayIp) entries.push(['IP refresh', span(gatewayIp.pollIntervalMs)], ['IP calendar', gatewayIp.timeZone], ['IP precision', count(gatewayIp.precision)],
    ['IP day / month retention', count(gatewayIp.dailyRetention) + ' / ' + count(gatewayIp.monthlyRetention)],
    ['Gateway sketch byte limit', bytes(gatewayIp.maxGatewayBytes)], ['IP disk limit', bytes(gatewayIp.maxDiskBytes)]);
  if (resourceHistory) entries.push(['Resource history poll', span(resourceHistory.pollIntervalMs)],
    ['Resource pending sample limit', count(resourceHistory.maxPendingSamples)], ['Resource query bucket limit', count(resourceHistory.maxQueryBuckets)],
    ['Historical GC pauses', flag(resourceHistory.gc?.enabled)],
    ...(resourceHistory.gc?.enabled ? [['GC pending slices', count(resourceHistory.gc.maxPendingSlices)],
      ['GC recording budget', bytes(resourceHistory.gc.maxRecordingBytes)]] : []),
    ['Resource bucket / retention', resourceHistory.tiers.map(tier => span(tier.resolutionSeconds * 1000) + ' / ' + span(tier.retentionSeconds * 1000)).join(' · ')]);
  if (performance) entries.push(['HTTP / EventBus performance', flag(performance.httpEnabled) + ' / ' + flag(performance.eventBusEnabled)],
    ['Performance refresh / late window', span(performance.pollIntervalMs) + ' / ' + span(performance.allowedLatenessSeconds * 1000)],
    ['Performance pending buckets', count(performance.maxPendingBuckets)],
    ['Performance query buckets / points', count(performance.maxQueryBuckets) + ' / ' + count(performance.maxQueryPoints)],
    ['Performance bucket / retention / bytes', performance.tiers.map(tier => span(tier.resolutionSeconds * 1000) + ' / '
      + span(tier.retentionSeconds * 1000) + ' / ' + bytes(tier.maxBytes)).join(' · ')]);
  if (infrastructureHistory) entries.push(['Queue / cache history', flag(infrastructureHistory.queuesEnabled) + ' / ' + flag(infrastructureHistory.cachesEnabled)],
    ['Infrastructure sample / poll interval', span(infrastructureHistory.sampleIntervalMs) + ' / ' + span(infrastructureHistory.pollIntervalMs)],
    ['Resources per node / pending samples', count(infrastructureHistory.maxResourcesPerNode) + ' / ' + count(infrastructureHistory.maxPendingSamples)],
    ['Infrastructure query bucket limit', count(infrastructureHistory.maxQueryBuckets)],
    ['Infrastructure bucket / retention', infrastructureHistory.tiers.map(tier =>
      span(tier.resolutionSeconds * 1000) + ' / ' + span(tier.retentionSeconds * 1000)).join(' · ')]);
  return section('Effective Management settings', null, [properties(entries), trends && tablePanel('Trend layers',
    ui('table', { class: 'resource-table telemetry-health-table' }, [
      ui('thead', ui('tr', ['Trend bucket', 'Retention', 'Committed bytes', 'Layer limit'].map(label => ui('th', { scope: 'col' }, label)))),
      ui('tbody', trends.tiers.map((tier, index) => ui('tr', { key: tier.resolutionSeconds }, [
        ui('th', { scope: 'row' }, span(tier.resolutionSeconds * 1000)), ui('td', span(tier.retentionSeconds * 1000)),
        ui('td', bytes(trendStorage?.tierUsedBytes[index])), ui('td', bytes(tier.maxBytes)),
      ]))),
    ])),
  ]);
}

function nodeSettings(node, onUnauthorized) {
  const settings = node.configuration;
  const policy = settings?.producer;
  const producer = node.producer;
  return ui('section', { id: 'telemetry-producer-details', class: 'telemetry-health-node-details',
    'aria-label': 'Settings for ' + node.name, tabindex: '-1' }, [
    ui('h3', 'Producer settings · ' + node.name),
    ui(InfrastructureInstanceTimeline, { key: node.nodeId, kind: 'PRODUCER', nodeId: node.nodeId, onUnauthorized }),
    producer && properties([
      ['Queue peak', count(producer.peakPendingRecords)], ['Pending bytes', bytes(producer.pendingBytes)],
      ['Submitted records', count(producer.submittedRecords)], ['Last local submission', timestamp(producer.lastSubmittedAt)],
      ['Last drop', timestamp(producer.lastDroppedAt)], ...Object.entries(dropReasons).map(([key, label]) => [label + ' drops', count(producer.drops[key])]),
    ]),
    settings ? properties([
      ['Event publication', policy?.enabledTypes.length ? 'Enabled' : 'Disabled'],
      ...(policy ? [
        ['Accepted event types', policy.enabledTypes.join(', ') || 'None'],
        ['Flush interval', span(policy.flushIntervalMs)], ['Flush batch records', count(policy.flushBatchSize)],
        ['Queue record limit', count(policy.maxPendingRecords)], ['Queue byte limit', limit(policy.maxPendingBytes)],
        ['Batch byte limit', limit(policy.maxBatchBytes)],
      ] : []),
      ['Live traffic window / bucket', span(settings.live.windowSeconds * 1000) + ' / ' + span(settings.live.bucketSeconds * 1000)],
      ['Live address / edge limits', count(settings.live.maxAddresses) + ' / ' + count(settings.live.maxEdges)],
      ...(settings.live.gatewayCountryData ? [['Gateway country data', settings.live.gatewayCountryData.toLowerCase().replaceAll('_', ' ')]] : []),
      ['Trend source', settings.trends ? span(settings.trends.resolutionSeconds * 1000) + ' buckets · ' + span(settings.trends.allowedLatenessSeconds * 1000) + ' late window' : 'Disabled'],
      ['JVM / environment measurements', flag(settings.resources.jvmEnabled) + ' / ' + flag(settings.resources.environmentEnabled)],
      ['Historical resource sampling', flag(settings.resources.historyEnabled)],
      ['HTTP / EventBus performance', flag(settings.performance?.httpEnabled) + ' / ' + flag(settings.performance?.eventBusEnabled)],
      ['Queue / cache history', flag(settings.infrastructureHistory?.queuesEnabled) + ' / ' + flag(settings.infrastructureHistory?.cachesEnabled)],
      ...(settings.infrastructureHistory ? [['Infrastructure sample interval', span(settings.infrastructureHistory.sampleIntervalMs)],
        ['Infrastructure resources / pending samples', count(settings.infrastructureHistory.maxResourcesPerNode) + ' / ' +
          count(settings.infrastructureHistory.maxPendingSamples)]] : []),
      ...(settings.performance ? [['Performance source bucket / pending limit', span(settings.performance.resolutionSeconds * 1000)
        + ' / ' + count(settings.performance.maxPendingBuckets)]] : []),
      ['GC pause sampling', flag(settings.resources.gc?.enabled)],
      ...(settings.resources.gc?.enabled ? [['GC pending slices', count(settings.resources.gc.maxPendingSlices)],
        ['GC recording budget', bytes(settings.resources.gc.maxRecordingBytes)]] : []),
      ...(settings.resources.sampleIntervalMs ? [['Resource sample interval', span(settings.resources.sampleIntervalMs)]] : []),
      ['Gateway daily / monthly IP', flag(settings.gatewayIp?.dailyEnabled) + ' / ' + flag(settings.gatewayIp?.monthlyEnabled)],
      ...(settings.gatewayIp ? [
        ['Gateway IP calendar and precision', settings.gatewayIp.timeZone + ' · ' + count(settings.gatewayIp.precision)],
        ['Gateway IP day / month retention', count(settings.gatewayIp.dailyRetention) + ' / ' + count(settings.gatewayIp.monthlyRetention)],
        ['Gateway sketch byte limit', bytes(settings.gatewayIp.maxGatewayBytes)],
      ] : []),
    ]) : ui('p', { class: 'data-empty' }, 'Current settings from this node are unavailable.'),
  ]);
}

function nodes(data, selectedId, selectNode, onUnauthorized) {
  const selected = data.nodes.find(node => node.nodeId === selectedId);
  return section('Node producers', data.nodeCollectionState, [
    data.omittedNodes > 0 && ui('p', { class: 'data-notice data-warning' }, count(data.omittedNodes) + ' nodes exceeded the configured health inventory limit.'),
    ui('p', { class: 'observation' }, 'Queue counters are per process. Submission records the local handoff to EventBus.'),
    data.nodes.length ? ui(InventoryGrid, {
      label: 'Telemetry producers', searchLabel: 'Search producers', statusLabel: 'Observation', metricLabel: 'Dropped records descending',
      filters: [],
      items: data.nodes.map(node => {
        const policy = node.configuration?.producer;
        const producer = node.producer;
        const enabled = policy?.enabledTypes.length !== 0;
        const dropped = producer ? Object.values(producer.drops).reduce((sum, value) => sum + value, 0) : null;
        const queued = !enabled ? 'Disabled' : producer ? [count(producer.pendingRecords),
          policy ? ' / ' + count(policy.maxPendingRecords) : ' (last known)'] : node.configuration ? 'Disabled' : '—';
        return {
          id: node.nodeId,
          title: node.name || node.nodeId,
          status: statusInfo(node.state),
          note: node.failure === 'departed' ? 'Left the cluster' : node.failure,
          metric: dropped,
          fields: [
            ['Last seen', lastSeen(node.lastSeenAt, data.observedAt)], ['Probe', span(node.latencyMs)],
            ['Queue', queued, enabled ? percentageOf(producer?.pendingRecords, policy?.maxPendingRecords) : null],
            ['Dropped', count(dropped)],
          ],
          action: ui('button', { type: 'button', class: 'data-button', 'aria-label': 'Inspect ' + node.name,
            'aria-expanded': node.nodeId === selectedId, 'aria-controls': node.nodeId === selectedId ? 'telemetry-producer-details' : null,
            onClick: () => selectNode(node.nodeId) }, node.nodeId === selectedId ? 'Close' : 'Inspect'),
        };
      }),
    }) : ui('p', { class: 'data-empty' }, 'No node health reports have been collected yet.'),
    selected && nodeSettings(selected, onUnauthorized),
  ]);
}

export const TelemetryHealthView = {
  initialize(_, { emit }) {
    const { get, signal } = useManagementData(emit);
    const snapshot = cell(null);
    const loading = cell(false);
    const selectedNode = cell(null);
    const error = cell('');
    let timer;
    async function refresh() {
      if (loading.value || signal.aborted) return;
      clearTimeout(timer);
      loading.value = true;
      try {
        const response = await get('telemetry/health');
        if (signal.aborted) return;
        snapshot.value = response;
        error.value = '';
      } catch (failure) {
        if (!signal.aborted && failure.status !== 401) error.value = snapshot.value
          ? 'Could not refresh telemetry health. Showing the last observation.' : 'Could not load telemetry health.';
      } finally {
        if (!signal.aborted) {
          loading.value = false;
          if (!document.hidden) timer = setTimeout(refresh, snapshot.value?.configuration.health.pollIntervalMs ?? 5000);
        }
      }
    }
    function visibilityChanged() {
      if (document.hidden) clearTimeout(timer);
      else refresh();
    }
    whenMounted(() => { document.addEventListener('visibilitychange', visibilityChanged); refresh(); });
    whenRemoved(() => { clearTimeout(timer); document.removeEventListener('visibilitychange', visibilityChanged); });
    function selectNode(id) {
      selectedNode.value = selectedNode.value === id ? null : id;
      if (selectedNode.value) afterUpdate(() => document.getElementById('telemetry-producer-details')?.focus());
    }

    return () => {
      const data = snapshot.value;
      return ui('div', { class: 'data-page telemetry-health-page' }, [
        actionBar(observation(data?.observedAt, 'Last observed'), [
          action('Refresh health', 'Refreshing…', loading.value, refresh, true),
        ]),
        errorMessage(error.value),
        !data && loading.value && ui('p', { class: 'data-empty', role: 'status' }, 'Loading telemetry health…'),
        data && [services(data), nodes(data, selectedNode.value, selectNode, () => emit('unauthorized')),
          managementConfig(data.configuration, data.trends?.storage)],
      ]);
    };
  },
};
