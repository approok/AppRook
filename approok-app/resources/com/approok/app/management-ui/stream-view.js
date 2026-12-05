import { cell, onChangeOf, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { count, errorMessage, measurement, observation, stateBadge, timelineRefreshControl,
  timestamp, useManagementData, useTimelineRefresh } from './management-view.js';

const pages = [['overview', 'Overview'], ['details', 'Transfer details'], ['flow', 'Message flow'], ['timeline', 'Activity timeline']];
const windows = [[30_000, '30 sec'], [120_000, '2 min'], [600_000, '10 min']];
const statuses = {
  ACTIVE: ['Active', 'neutral'], COMPLETED: ['Completed', 'good'], INTERRUPTED: ['Interrupted', 'danger'],
  AWAITING_ACK: ['Awaiting ACK', 'warning'], ACKNOWLEDGED: ['Acknowledged', 'good'],
  FINAL_ACK: ['Final ACK', 'good'], FAILED: ['Failed before ACK', 'danger'],
};
const bytes = value => Number.isFinite(value) ? count(value) + ' B' : '—';
const kibRate = value => measurement(value / 1024, ' KiB/s');
const partRate = value => measurement(value, ' parts/s');
const transferName = transfer => (transfer.file ? 'File transfer ' : 'Stream transfer ') + '#' + transfer.id;
const acknowledged = outcome => outcome === 'ACKNOWLEDGED' || outcome === 'FINAL_ACK';
const status = key => stateBadge(...(statuses[key] ?? ['Unknown', 'neutral']));
const href = page => page === 'overview' ? '#stream' : '#stream?id=' + page;
const utc = new Intl.DateTimeFormat(undefined, { timeZone: 'UTC', hour: '2-digit', minute: '2-digit', second: '2-digit',
  fractionalSecondDigits: 3, hourCycle: 'h23' });
const time = value => utc.format(value) + ' UTC';

function latestPart(transfer) {
  return transfer?.parts.at(-1);
}

function phaseEvents(transfers) {
  return transfers.flatMap(transfer => transfer.parts.flatMap(part => [
    { at: part.startedAt, type: 'STARTED', transfer, part },
    ...(part.writtenAt == null ? [] : [{ at: part.writtenAt, type: 'WRITTEN', transfer, part }]),
    ...(part.resolvedAt == null ? [] : [{ at: part.resolvedAt, type: part.outcome, transfer, part }]),
  ])).sort((first, second) => first.at - second.at || first.part.sequence - second.part.sequence);
}

function transferRange(report, size) {
  const to = report.observedAt;
  const from = Math.max(report.historyFromMs, to - size);
  return { from: Math.min(from, to - 1), to };
}

function timelineData(report, range) {
  const width = report.bucketMs;
  const indexed = new Map(report.timeline.map(bucket => [bucket.fromMs, bucket]));
  const totals = { filesStarted: 0, filesCompleted: 0, filesInterrupted: 0, sourceBytes: 0, acknowledgedBytes: 0 };
  const groups = [];
  for (let start = Math.ceil(range.from / width) * width; start + width <= range.to; start += width) {
    const data = indexed.get(start);
    for (const name of Object.keys(totals)) totals[name] += data?.[name] ?? 0;
    groups.push({
      at: start + width, start, ...totals,
      partsPerSecond: (data?.acknowledgedParts ?? 0) * 1000 / width,
      writtenPartsPerSecond: (data?.writtenParts ?? 0) * 1000 / width,
      acknowledgedPerSecond: (data?.acknowledgedBytes ?? 0) * 1000 / width,
      writtenPerSecond: (data?.socketWriteBytes ?? 0) * 1000 / width,
      unknown: data?.unknownByteAcks ?? 0,
    });
  }
  return groups;
}

const charts = [
  { title: 'File transfers', format: count,
    lines: [['filesStarted', 'Started', 'send'], ['filesCompleted', 'Completed', 'ack'], ['filesInterrupted', 'Interrupted', 'fail']] },
  { title: 'File size and byte progress', format: bytes,
    lines: [['sourceBytes', 'Declared file size', 'send'], ['acknowledgedBytes', 'Source bytes ACKed', 'ack']] },
  { title: 'Source payload ACK rate', format: kibRate, bars: true, lines: [['acknowledgedPerSecond', 'Source payload', 'ack']] },
  { title: 'Part progress rate', format: partRate, bars: true,
    lines: [['partsPerSecond', 'Peer ACKs', 'ack'], ['writtenPartsPerSecond', 'Socket writes', 'send']] },
  { title: 'Serialized socket write rate', format: kibRate, bars: true, lines: [['writtenPerSecond', 'Serialized frames', 'send']] },
];

function rateGroups(rows, lines, x, minimumBarWidth) {
  if (rows.length === 0) return { bins: [], combined: false };
  const bucketWidth = x(rows[0].at) - x(rows[0].start);
  const minimumGroupWidth = minimumBarWidth * lines.length;
  if (bucketWidth >= minimumGroupWidth) {
    return { combined: false, bins: rows.map(row => ({
      x: x(row.start), width: bucketWidth, id: row.start, peaks: lines.map(([key]) => row[key]),
    })) };
  }
  // Adjacent half-second buckets may land on the same screen pixels.
  // Reserve disjoint slots and keep the peak of each series in a shared slot.
  const slots = Math.max(1, Math.floor(500 / minimumGroupWidth));
  const width = 500 / slots;
  const bins = new Map();
  for (const row of rows) {
    const id = Math.min(slots - 1, Math.floor(x((row.start + row.at) / 2) / width));
    let bin = bins.get(id);
    if (!bin) {
      bin = { id, x: id * width, width, peaks: lines.map(() => 0) };
      bins.set(id, bin);
    }
    lines.forEach(([key], index) => { bin.peaks[index] = Math.max(bin.peaks[index], row[key]); });
  }
  return { bins: [...bins.values()], combined: true };
}

function historyChart(chart, range, rows, cursor, plot, minimumBarWidth) {
  const selected = rows.findLast(row => row.at <= cursor);
  const maximum = Math.max(1, ...rows.flatMap(row => chart.lines.map(([key]) => row[key])));
  const x = at => 500 * (at - range.from) / (range.to - range.from);
  const y = amount => 62 - 61 * amount / maximum;
  const rates = chart.bars && rateGroups(rows, chart.lines, x, minimumBarWidth);
  const mark = ([key, label, tone], index) => {
    if (!chart.bars) {
      const line = ['M0 62', ...rows.map(row => 'H' + x(row.at) + ' V' + y(row[key])), 'H500'].join(' ');
      return ui('path', { key, d: line, class: ['stream-chart-line', 'stream-chart-' + tone], fill: 'none', 'vector-effect': 'non-scaling-stroke' });
    }
    return ui('g', { key, class: 'stream-chart-' + tone }, rates.bins.filter(bin => bin.peaks[index] > 0).map(bin => {
      const width = bin.width / chart.lines.length;
      const inset = width * 0.08;
      const top = y(bin.peaks[index]);
      return ui('rect', { key: bin.id, class: 'stream-chart-bar',
        x: bin.x + index * width + inset, y: top, width: width - 2 * inset, height: 62 - top,
      });
    }));
  };
  return ui('figure', { class: 'stream-chart', 'aria-label': chart.title }, [
    ui('figcaption', [ui('strong', chart.title),
      ui('div', { class: 'stream-chart-legend' }, chart.lines.map(([key, label, tone]) =>
        ui('span', { key, class: 'stream-chart-' + tone }, [label, ' ', ui('b', selected ? chart.format(selected[key]) : '—')]))),
      rates?.combined && ui('span', { class: 'observation' }, 'Nearby buckets show their peak rate per series.'),
    ]),
    ui('div', { class: 'stream-chart-axis' }, [
      ui('div', { class: 'observation', 'aria-hidden': 'true' }, [ui('span', chart.format(maximum)), ui('span', '0')]),
      ui('svg', { bind: plot, viewBox: '0 0 500 64', preserveAspectRatio: 'none', 'aria-hidden': 'true' }, [
        ...[1, 32, 62].map(tick => ui('line', { key: tick, x1: 0, x2: 500, y1: tick, y2: tick, class: 'stream-chart-gridline' })),
        ui('line', { x1: x(cursor), x2: x(cursor), y1: 0, y2: 63, class: 'stream-chart-cursor' }),
        ...chart.lines.map(mark),
      ]),
    ]),
  ]);
}

const HistoryChart = {
  initialize(props) {
    const plot = cell(null);
    const minimumBarWidth = cell(0);
    onChangeOf(plot, (element, _, cleanup) => {
      if (!element || !props.chart.bars) return;
      const observer = new ResizeObserver(([entry]) => {
        const width = entry.contentRect.width;
        // Reserve two visible CSS pixels per measured rate bar at long windows.
        minimumBarWidth.value = width > 0 ? 500 * 2 / (0.84 * width) : 0;
      });
      observer.observe(element);
      cleanup(() => observer.disconnect());
    }, { flush: 'post' });
    return () => historyChart(props.chart, props.range, props.rows, props.cursor, plot, minimumBarWidth.value);
  },
};

const outbound = 'M0 50 C74 50 78 25 150 25 H210 C282 25 286 50 360 50';
const inbound = 'M360 50 C286 50 282 76 210 76 H150 C78 76 74 50 0 50';

function flowMap(phase, pulse) {
  const ack = phase && acknowledged(phase.type);
  const reverse = pulse && ack;
  const outgoing = pulse && (phase?.type === 'WRITTEN' || phase?.type === 'STARTED');
  const returnLabel = ack ? (phase.type === 'FINAL_ACK' ? '← Final ACK' : '← Peer ACK')
    : phase?.type === 'FAILED' ? 'No ACK' : phase ? 'Awaiting ACK' : 'No outcome yet';
  const node = (label, caption, icon) => ui('div', { class: 'stream-flow-node' }, [
    ui('span', { class: 'stream-flow-icon', 'aria-hidden': 'true' }, icon), ui('strong', label), ui('span', { class: 'observation' }, caption),
  ]);
  return ui('div', { class: 'stream-flow-map' }, [
    node('Sender', 'Management JVM', '↑'),
    ui('div', { class: 'stream-flow-links', role: 'img', 'aria-label': 'Part toward receiver. ' + returnLabel }, [
      ui('svg', { viewBox: '0 0 360 100', preserveAspectRatio: 'none', 'aria-hidden': 'true' }, [
        ui('path', { d: outbound, fill: 'none', class: 'stream-route-out', 'vector-effect': 'non-scaling-stroke' }),
        ui('path', { d: inbound, fill: 'none', class: ['stream-route-in', { 'stream-route-missing': !ack }], 'vector-effect': 'non-scaling-stroke' }),
        (reverse || outgoing) && ui('circle', { key: pulse, r: 3, class: ['stream-flow-pulse', reverse ? 'stream-route-in' : 'stream-route-out'],
          'vector-effect': 'non-scaling-stroke' }, ui('animateMotion', { path: reverse ? inbound : outbound, dur: '0.7s', repeatCount: 1 })),
      ]),
      ui('span', { class: 'stream-route-label stream-route-label-out' }, 'Part attempt →'),
      ui('span', { class: 'stream-route-label stream-route-label-in' }, returnLabel),
    ]),
    node('Receiver', 'TCP peer', '↓'),
  ]);
}

function partDetails(part) {
  if (!part) return ui('p', { class: 'data-empty' }, 'No part observed for this transfer.');
  return ui('div', { class: 'stream-unit' }, [
    ui('div', { class: 'stream-row' }, [ui('h3', 'Part #' + count(part.sequence)), status(part.outcome)]),
    ui('dl', { class: 'stream-properties' }, [
      ['Source byte range', part.startPosition == null ? 'Start unavailable · ends at ' + bytes(part.endPosition)
        : count(part.startPosition) + '–' + count(part.endPosition) + ' B · end exclusive'],
      ['Admitted', timestamp(part.startedAt)],
      ['Local socket write', part.writtenAt == null ? 'No write completion observed' : timestamp(part.writtenAt)],
      ['Peer outcome', part.resolvedAt == null ? 'Still awaiting ACK' : timestamp(part.resolvedAt)],
    ].map(([label, value]) => ui('div', { key: label }, [ui('dt', label), ui('dd', value)]))),
  ]);
}

function partPicker(transfer, selection, select) {
  return ui('div', { class: 'stream-row stream-part-picks', role: 'group', 'aria-label': 'Parts' },
    transfer.parts.map(part => ui('button', { key: part.sequence, class: 'data-button stream-pick', type: 'button',
      'aria-pressed': part === selection, onClick: () => select(transfer.id, part.sequence),
    }, [ui('strong', 'Part #' + count(part.sequence)), ui('span', { class: 'observation' }, 'Ends at ' + bytes(part.endPosition)), status(part.outcome)])));
}

export const StreamView = {
  initialize(props, { emit }) {
    const { get, signal } = useManagementData(emit);
    const report = cell(null);
    const error = cell('');
    const transferId = cell(null);
    const partId = cell(null);
    const windowMs = cell(windows[0][0]);
    const frozen = cell(null);
    const cursor = cell(null);
    const playing = cell(false);
    const replayPhase = cell(null);
    const pulse = cell(0);
    const motionQuery = matchMedia('(prefers-reduced-motion: reduce)');
    const motion = cell(!motionQuery.matches);
    const interval = () => report.value?.refreshIntervalMs ?? 5000;
    const refresh = useTimelineRefresh(signal, load, interval);
    let animation = 0;
    let partTimers = [];
    let pulseTimer;
    const chartSample = selectValue(() => {
      const snapshot = frozen.value ?? report.value;
      if (!snapshot) return null;
      const range = transferRange(snapshot, windowMs.value);
      return { snapshot, range, rows: timelineData(snapshot, range), events: phaseEvents(snapshot.transfers) };
    });

    async function load(requestSignal) {
      try {
        const next = await get('stream/transfers', requestSignal);
        if (requestSignal.aborted) return;
        report.value = next;
        error.value = '';
      } catch (failure) {
        if (requestSignal.aborted || failure.status === 401) return;
        if (failure.status === 403) {
          report.value = null;
          resetReplay();
          error.value = 'Your account does not have access to Stream activity.';
        } else error.value = report.value
          ? 'Could not refresh Stream activity. Showing the last observation.' : 'Could not load Stream activity.';
      }
    }

    function stopAnimation() {
      cancelAnimationFrame(animation);
      clearTimeout(pulseTimer);
      partTimers.forEach(clearTimeout);
      partTimers = [];
      playing.value = false;
      pulse.value = 0;
    }

    function resetReplay() {
      stopAnimation();
      frozen.value = null;
      cursor.value = null;
      replayPhase.value = null;
    }

    function updateMotion() {
      motion.value = !motionQuery.matches;
    }
    whenMounted(() => {
      motionQuery.addEventListener('change', updateMotion);
      refresh.refresh();
    });
    whenRemoved(() => {
      stopAnimation();
      motionQuery.removeEventListener('change', updateMotion);
    });
    onChangeOf(() => props.page, resetReplay);

    function selectTransfer(id) {
      stopAnimation();
      replayPhase.value = null;
      transferId.value = id;
      partId.value = null;
    }

    function selectPart(transfer, id) {
      stopAnimation();
      replayPhase.value = null;
      transferId.value = transfer;
      partId.value = id;
    }

    function showPulse(phase) {
      replayPhase.value = phase;
      clearTimeout(pulseTimer);
      pulse.value++;
      pulseTimer = setTimeout(() => { pulse.value = 0; }, 740);
    }

    function replayPart(transfer, part) {
      stopAnimation();
      const phases = phaseEvents([{ ...transfer, parts: [part] }]);
      if (!motion.value) {
        replayPhase.value = phases.at(-1);
        return;
      }
      showPulse(phases[0]);
      partTimers = phases.slice(1).map((phase, index) => setTimeout(() => showPulse(phase), (index + 1) * 740));
    }

    function overview(snapshot) {
      return [
        ui('dl', { class: 'stream-summary' }, [
          ['Awaiting ACK', snapshot.pendingLinks], ['Files completed', snapshot.filesCompleted],
          ['Files interrupted', snapshot.filesInterrupted], ['Declared file size', snapshot.sourceBytes, bytes],
        ].map(([label, value, format = count]) => ui('div', { key: label, class: 'data-panel' },
          [ui('dt', label), ui('dd', format(value))]))),
        ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Recent transfers' }, [
          ui('div', { class: 'stream-row stream-between' }, [ui('h2', 'Recent transfers'),
            ui('a', { class: 'data-button', href: href('timeline') }, 'View timeline')]),
          snapshot.transfers.map(transfer => ui('div', { key: transfer.id, class: 'stream-transfer-row' }, [
            ui('div', [ui('strong', transferName(transfer)), ' ', status(transfer.state)]),
            ui('span', { class: 'observation' }, 'Last ACK ' + bytes(transfer.lastAcknowledgedPosition) +
              ' · Source ' + bytes(transfer.sourceSize) + ' · ' + count(transfer.pendingParts) + ' pending'),
            ui('a', { class: 'data-button', href: href('details'), onClick: () => selectTransfer(transfer.id) }, 'Inspect transfer'),
          ])),
          !snapshot.transfers.length && ui('p', { class: 'data-empty' }, 'No socket transfers observed in this JVM.'),
        ]),
      ];
    }

    function unavailable(kind, id, emptyMessage) {
      return id == null ? ui('p', { class: 'data-empty' }, emptyMessage) : ui('p', {
        class: 'data-notice', role: 'status',
      }, kind + ' #' + count(id) + ' is no longer in the retained observations.');
    }

    function details(snapshot, transfer, part) {
      return ui('div', { class: 'stream-detail-layout' }, [
        ui('div', { class: 'stream-side-list', 'aria-label': 'Transfer inventory' },
          snapshot.transfers.map(item => ui('button', { key: item.id, type: 'button', class: 'data-panel stream-transfer-pick',
            onClick: () => selectTransfer(item.id), 'aria-pressed': item === transfer,
          }, [ui('strong', transferName(item)), status(item.state)]))),
        ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Transfer report' }, transfer ? [
          ui('div', { class: 'stream-row stream-between' }, [ui('h2', transferName(transfer)), status(transfer.state)]),
          ui('dl', { class: 'stream-properties stream-record-metrics' }, [
            ['Last acknowledged offset', bytes(transfer.lastAcknowledgedPosition)],
            ['Source size', bytes(transfer.sourceSize)], ['Parts awaiting ACK', count(transfer.pendingParts)],
          ].map(([label, value]) => ui('div', { key: label }, [ui('dt', label), ui('dd', value)]))),
          partPicker(transfer, part, selectPart), part ? partDetails(part) : unavailable('Part', partId.value, 'No part observations yet.'),
          ui('h3', 'ACK history'),
          ui('ol', { class: 'stream-ack-list' }, transfer.parts.filter(item => item.resolvedAt != null).map(item =>
            ui('li', { key: item.sequence, class: 'stream-row stream-between' }, [status(item.outcome),
              ui('span', bytes(item.endPosition)), observation(item.resolvedAt)]))),
          transfer.partsLimited && ui('p', { class: 'observation' }, 'Showing the most recent parts of this transfer.'),
          ui('a', { href: href('flow') }, 'View message flow'),
        ] : unavailable('Transfer', transferId.value, 'No transfer observations yet.')),
      ]);
    }

    function flow(snapshot, transfer, part) {
      const missingTransfer = !transfer && transferId.value != null;
      const phase = part && (replayPhase.value?.part.sequence === part.sequence ? replayPhase.value
        : phaseEvents([{ ...transfer, parts: [part] }]).at(-1));
      return ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Message flow' }, [
        (snapshot.transfers.length > 0 || missingTransfer) && ui('div', { class: 'stream-row stream-between' }, [
          ui('label', { class: 'history-field' }, [ui('span', 'Transfer'), ui('select', { value: transfer?.id ?? transferId.value,
            onChange: event => selectTransfer(Number(event.target.value)),
          }, [
            missingTransfer && ui('option', { value: transferId.value, disabled: true }, 'Transfer #' + count(transferId.value) + ' unavailable'),
            ...snapshot.transfers.map(item => ui('option', { key: item.id, value: item.id }, transferName(item))),
          ])]),
          part && ui('button', { type: 'button', class: 'data-button', onClick: () => replayPart(transfer, part) }, 'Replay part'),
        ]),
        transfer ? [
          partPicker(transfer, part, selectPart),
          part ? [flowMap(phase, motion.value && pulse.value), partDetails(part),
            ui('p', { class: 'observation' }, 'Local socket writes and matching peer ACKs are recorded separately.')]
            : unavailable('Part', partId.value, 'No part observations yet.'),
        ] : unavailable('Transfer', transferId.value, 'No transfer observations yet.'),
      ]);
    }

    function timeline() {
      const { snapshot: sample, range, rows, events: history } = chartSample.value;
      const position = Math.max(range.from, Math.min(range.to, cursor.value ?? range.to));
      const events = history.filter(event => event.at >= range.from && event.at <= range.to);
      const current = events.findLast(event => event.at <= position);
      const lastAck = current && history.findLast(event => event.transfer.id === current.transfer.id
        && event.at <= position && acknowledged(event.type));

      function seek(event) {
        stopAnimation();
        frozen.value = sample;
        cursor.value = event.currentTarget.valueAsNumber;
      }

      function toggle() {
        if (playing.value) {
          stopAnimation();
          return;
        }
        frozen.value = sample;
        let previous = position >= range.to ? null : current;
        const origin = position >= range.to ? range.from : position;
        const startedAt = performance.now();
        const speed = Math.max(1, (range.to - origin) / 12_000);
        playing.value = true;
        cursor.value = origin;
        const advance = now => {
          if (!playing.value) return;
          const next = Math.min(range.to, Math.round(origin + Math.max(0, now - startedAt) * speed));
          cursor.value = next;
          const active = events.findLast(event => event.at <= next);
          if (active && active !== previous) showPulse(active);
          previous = active;
          if (next === range.to) playing.value = false;
          else animation = requestAnimationFrame(advance);
        };
        animation = requestAnimationFrame(advance);
      }

      return [
        ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Timeline controls' }, [
          ui('div', { class: 'stream-row stream-between' }, [
            ui('label', { class: 'history-field' }, [ui('span', 'Chart time window'), ui('select', { value: windowMs.value,
              onChange: event => { windowMs.value = Number(event.target.value); resetReplay(); },
            }, windows.map(([value, label]) => ui('option', { key: value, value }, label)))]),
            ui('div', { class: 'stream-row' }, [
              ui('button', { type: 'button', class: 'data-button', onClick: toggle }, playing.value ? 'Pause replay'
                : position < range.to ? 'Resume replay' : 'Replay window'),
              frozen.value && ui('button', { type: 'button', class: 'data-button', onClick: resetReplay }, 'Follow latest'),
            ]),
          ]),
          ui('div', { class: 'stream-time' }, [
            ui('div', { class: 'stream-row stream-between' }, [ui('label', { for: 'stream-cursor' }, 'Time cursor'),
              ui('span', { class: 'observation' }, time(position))]),
            ui('input', { id: 'stream-cursor', type: 'range', min: range.from, max: range.to, step: 1,
              value: position, onInput: seek, 'aria-valuetext': time(position) }),
            ui('div', { class: 'stream-row stream-between observation' }, [ui('span', time(range.from)), ui('span', time(range.to))]),
          ]),
        ]),
        ui('div', { class: 'stream-timeline-layout' }, [
          ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Stream activity charts' }, [
            ...charts.map(chart => ui(HistoryChart, { key: chart.title, chart, range, rows, cursor: position })),
            ui('p', { class: 'observation' }, 'Rates use completed ' + count(sample.bucketMs) + ' ms buckets. Count and byte totals are for this window.'),
            rows.some(row => row.unknown) && ui('p', { class: 'observation' }, 'Some ACKs have no measured source byte range.'),
          ]),
          ui('section', { class: 'data-panel stream-panel', 'aria-label': 'Flow at cursor' }, [
            ui('h2', 'Flow at cursor'),
            flowMap(current, motion.value && frozen.value && pulse.value),
            current ? ui('div', { class: 'stream-unit' }, [
              ui('strong', transferName(current.transfer) + ' · Part #' + count(current.part.sequence)),
              ui('span', { class: 'observation' }, (statuses[current.type]?.[0] ??
                (current.type === 'WRITTEN' ? 'Local socket write completed' : 'Part admitted')) +
                ' · Ends at ' + bytes(current.part.endPosition)),
              ui('span', { class: 'observation' }, 'Last ACK · ' + bytes(lastAck?.part.endPosition)),
              ui('span', { class: 'observation' }, time(current.at)),
            ]) : ui('p', { class: 'observation' }, 'No retained part phase at this time.'),
          ]),
        ]),
      ];
    }

    return () => {
      const snapshot = report.value;
      const page = pages.some(([key]) => key === props.page) ? props.page : 'overview';
      const transfer = transferId.value == null ? snapshot?.transfers[0] : snapshot?.transfers.find(item => item.id === transferId.value);
      const part = partId.value == null ? latestPart(transfer) : transfer?.parts.find(item => item.sequence === partId.value);
      const sections = { overview: () => overview(snapshot), details: () => details(snapshot, transfer, part),
        flow: () => flow(snapshot, transfer, part), timeline };
      return ui('div', { class: 'data-page stream-page' }, [
        ui('nav', { class: 'stream-row stream-nav', 'aria-label': 'Stream views' }, pages.map(([key, label]) =>
          ui('a', { key, class: 'data-button', href: href(key), 'aria-current': page === key ? 'page' : null,
            onClick: resetReplay }, label))),
        ui('div', { class: 'data-toolbar' }, [timelineRefreshControl(refresh, interval()), observation(snapshot?.observedAt, 'Last observed')]),
        ui('p', { class: 'observation' }, 'Sender observations in this Management JVM.'),
        errorMessage(error.value),
        !snapshot && !error.value && ui('p', { class: 'data-empty', role: 'status' }, 'Loading Stream activity…'),
        snapshot && sections[page](),
        snapshot?.evictedTransfers > 0 && ui('p', { class: 'observation' }, 'Older transfer details have expired. Timeline counts are retained independently.'),
      ]);
    };
  },
};
