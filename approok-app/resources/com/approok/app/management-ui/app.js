import { afterUpdate, cell, mountUi, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { authenticate, clearManagementCredentials } from './management-api.js';
import { ClustersView } from './cluster-node-views.js';
import './nodes-inventory.js';
import { NodeTimelineView } from './node-timeline-view.js';
import { pageBanner } from './management-view.js';
import { CachesView } from './cache-views.js';
import { HttpServersView } from './http-server-views.js';
import { TcpServersView } from './tcp-server-views.js';
import { ConsumersView, QueuesView } from './queue-consumer-views.js';
import { TrafficView } from './traffic-view.js';
import { TelemetryHealthView } from './telemetry-health-view.js';
import { OverviewView } from './overview-view.js';
import { MqttView } from './mqtt-view.js';
import { StreamView } from './stream-view.js';

const mqttSections = [
  { id: 'mqtt', title: 'MQTT overview', label: 'Overview', description: 'Live sessions, message rates and delivery queues' },
  { id: 'mqtt-brokers', title: 'MQTT brokers', label: 'Brokers', description: 'Listeners, storage and client sessions by broker' },
  { id: 'mqtt-flow', title: 'MQTT message flow', label: 'Message flow', description: 'Publications and deliveries by broker and QoS' },
];
const groups = [
  {
    title: 'Infrastructure',
    sections: [
      { id: 'clusters', title: 'Clusters', description: 'Cluster topology and membership' },
      { id: 'nodes', title: 'Nodes', description: 'Node health and configuration' },
      { id: 'caches', title: 'Caches', description: 'Cache stores and replication' },
      { id: 'queues', title: 'Queues', description: 'Queue depth and processing' },
    ],
  },
  {
    title: 'Runtime',
    mqtt: true,
    sections: [
      { id: 'http-servers', title: 'HTTP servers', description: 'HTTP endpoints and requests' },
      { id: 'tcp-servers', title: 'TCP servers', description: 'TCP listeners and connections' },
      { id: 'stream', title: 'Stream', description: 'Socket link acknowledgements from senders running in this Management JVM.' },
      { id: 'consumers', title: 'Consumers', description: 'Event bus consumers' },
      { id: 'traffic', title: 'Traffic', description: 'Cluster traffic and gateway ingress' },
      { id: 'telemetry-health', title: 'Telemetry Health', description: 'Collection, storage and effective settings' },
    ],
  },
];
const sections = [...groups.flatMap(group => group.sections), ...mqttSections];
const overview = {
  id: 'overview', title: 'Overview', description: 'Monitor cluster health, workloads, and traffic from one dashboard.',
};
const iconPaths = {
  system: 'M3 4h18v13H3z M12 17v3 M8 20h8',
  light: 'M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0 M12 2v2m0 16v2M2 12h2m16 0h2M5 5l1.5 1.5m11 11L19 19M5 19l1.5-1.5m11-11L19 5',
  dark: 'M20.5 14.5A9 9 0 0 1 9.5 3.5a9 9 0 1 0 11 11Z',
  collapse: 'M3 4h18v16H3z M9 4v16 M16 9l-3 3 3 3',
  expand: 'M3 4h18v16H3z M9 4v16 M14 9l3 3-3 3',
  overview: 'M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z',
  clusters: 'M9 3h6v5H9z M3 16h6v5H3z M15 16h6v5h-6z M12 8v4 M6 16v-4h12v4',
  nodes: 'M3 4h18v6H3z M3 14h18v6H3z M7 7h1m-1 10h1',
  caches: 'M4 6a8 3 0 1 0 16 0 8 3 0 1 0-16 0v12c0 4 16 4 16 0V6 M4 12c0 4 16 4 16 0',
  queues: 'M4 5h1m4 0h11M4 12h1m4 0h11M4 19h1m4 0h11',
  'http-servers': 'M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0 M3 12h18 M12 3q-8 9 0 18 8-9 0-18Z',
  'tcp-servers': 'M4 8h16l-4-4m4 12H4l4 4',
  stream: 'M3 10v4m4-8v12m5-15v18m5-15v12m4-8v4',
  consumers: 'M4 4h16v12h-9l-5 4v-4H4z M8 8h8m-8 4h5',
  traffic: 'M3 20h18 M5 16v-5m5 5V4m5 12V8m5 8v-3',
  'telemetry-health': 'M2 12h5l3-8 4 16 3-8h5',
  mqtt: 'M5 19a1 1 0 1 0 0 .1 M4 12a8 8 0 0 1 8 8 M4 6a14 14 0 0 1 14 14 M4 2a18 18 0 0 1 18 18',
  'mqtt-overview': 'M3 17a9 9 0 1 1 18 0H3z M12 13l4-4 M12 7v1 M6 13h1m10 0h1',
  'mqtt-brokers': 'M3 5h7v6H3z M14 5h7v6h-7z M6 11v5h12v-5 M12 16v4',
  'mqtt-flow': 'M3 5h18v14H3z M3 6l9 7 9-7',
};

function icon(name) {
  return ui('svg', { viewBox: '0 0 24 24', width: 18, height: 18, 'aria-hidden': 'true',
    fill: 'none', stroke: 'currentColor', 'stroke-width': 1.8, 'stroke-linejoin': 'round', 'stroke-linecap': 'round' },
  ui('path', { d: iconPaths[name] }));
}

const ThemePicker = {
  initialize() {
    const selected = cell(managementTheme.mode);
    const failed = cell(false);
    function choose(mode) {
      failed.value = !managementTheme.select(mode);
      selected.value = mode;
    }
    return () => ui('div', { class: 'theme-picker' }, [
      ui('div', { role: 'group', 'aria-label': 'Theme', class: 'theme-options' },
        ['System', 'Light', 'Dark'].map(label => {
          const mode = label.toLowerCase();
          return ui('button', { type: 'button', 'aria-pressed': selected.value === mode,
            onClick: () => choose(mode) }, [icon(mode), label]);
        })),
      failed.value && ui('p', { class: 'theme-notice', role: 'status' },
        'Theme could not be saved. It applies to this page only.'),
    ]);
  },
};

function brand() {
  return ui('div', { class: 'brand' }, [
    ui('span', { class: 'brand-mark', 'aria-hidden': 'true' }),
    ui('span', { class: 'brand-text' }, ['AppRook', ui('span', 'Management')]),
  ]);
}

const LoginView = {
  initialize(props, { emit }) {
    const userName = cell('');
    const password = cell('');
    const passwordVisible = cell(false);
    const error = cell('');
    const busy = cell(false);

    async function signIn(event) {
      event.preventDefault();
      if (busy.value || !userName.value || !password.value) return;
      if (userName.value.includes(':')) {
        error.value = 'Enter a username without a colon.';
        return;
      }

      busy.value = true;
      error.value = '';
      const submittedUser = userName.value;
      try {
        const response = await authenticate(submittedUser, password.value);
        if (response.status === 204) {
          emit('authenticated', submittedUser);
          return;
        }
        error.value = response.status === 401 || response.status === 403
          ? 'Sign-in failed. Check your username and password.'
          : 'The management sign-in service is unavailable. Try again in a moment.';
      } catch {
        error.value = 'Could not reach the management sign-in service. Check your connection and try again.';
      } finally {
        password.value = '';
        passwordVisible.value = false;
        busy.value = false;
      }
    }

    return () => ui('main', { class: 'management-login' }, [
      ui('section', { class: 'login-panel', 'aria-labelledby': 'sign-in-heading' }, [
        ui(ThemePicker),
        ui('div', { class: 'login-card' }, [
          brand(),
          ui('h1', { id: 'sign-in-heading' }, 'Sign in'),
          ui('p', { class: 'login-copy' }, 'Use your AppRook management account.'),
          props.notice && ui('p', { class: 'login-notice', role: 'status' }, props.notice),
          ui('form', { method: 'post', onSubmit: signIn, 'aria-busy': busy.value }, [
            ui('div', { class: 'field' }, [
              ui('label', { for: 'username' }, 'Username'),
              ui('input', {
                id: 'username', name: 'username', type: 'text', required: true,
                autocomplete: 'username', autocapitalize: 'none', spellcheck: false, value: userName.value,
                onInput: event => { userName.value = event.target.value; },
              }),
            ]),
            ui('div', { class: 'field' }, [
              ui('label', { for: 'password' }, 'Password'),
              ui('div', { class: 'password-field' }, [
                ui('input', {
                  id: 'password', name: 'password', type: passwordVisible.value ? 'text' : 'password',
                  required: true, autocomplete: 'current-password', value: password.value,
                  onInput: event => { password.value = event.target.value; },
                }),
                ui('button', {
                  class: 'text-button', type: 'button', 'aria-controls': 'password',
                  onClick: () => { passwordVisible.value = !passwordVisible.value; },
                }, passwordVisible.value ? 'Hide' : 'Show'),
              ]),
            ]),
            error.value && ui('p', { class: 'form-error', role: 'alert' }, [
              ui('span', { class: 'form-error-icon', 'aria-hidden': 'true' }, '!'),
              ui('span', error.value),
            ]),
            ui('button', {
              class: 'primary-button', type: 'submit', disabled: busy.value,
            }, [busy.value ? 'Signing in…' : 'Sign in', ui('span', { 'aria-hidden': 'true' }, '→')]),
          ]),
        ]),
      ]),
    ]);
  },
};

const ConsoleView = {
  initialize(props, { emit }) {
    const main = cell(null);
    const menuButton = cell(null);
    const menuOpen = cell(false);
    const collapsed = cell(false);
    const mobile = window.matchMedia('(max-width: 840px)');
    const inventory = cell(null);
    const steps = new Map();
    function readRoute() {
      const [id, query] = location.hash.slice(1).split('?', 2);
      const params = new URLSearchParams(query);
      const section = sections.find(section => section.id === id) ?? overview;
      const step = steps.get(history.state?.managementStep);
      return {
        section, step,
        nodeId: id === 'nodes' ? params.get('nodeId') : null,
        resourceId: params.get('id'),
        topic: params.get('topic'),
      };
    }
    const route = cell(readRoute());
    const mqttOpen = cell(mqttSections.includes(route.value.section));
    const maintenanceOpen = cell(false);
    const current = selectValue(() => route.value.section);
    const unauthorized = () => emit('unauthorized');

    function followNode(event) {
      if (event.defaultPrevented || event.button || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
      const link = event.target.closest('a[href]');
      if (!link || link.target || link.hasAttribute('download')) return;
      const { section, step, nodeId } = route.value;
      if (nodeId != null) {
        if (step && link.hasAttribute('data-return')) {
          event.preventDefault();
          history.back();
        }
        return;
      }
      if (!['overview', 'nodes'].includes(section.id) || !link.hash.startsWith('#nodes?')) return;
      const next = new URLSearchParams(link.hash.slice(7)).get('nodeId');
      if (!next) return;
      event.preventDefault();
      const key = crypto.getRandomValues(new Uint32Array(4)).join('-');
      const panel = main.value.querySelector('#node-summary');
      steps.set(key, {
        ...inventory.value?.capture(), source: section.id, nodeId: next,
        panelNodeId: panel?.dataset.nodeId ?? null, quick: link === panel?.querySelector('a'),
        atlas: link.matches('.atlas-details-link'), scroll: window.scrollY,
      });
      const state = { ...history.state, managementStep: key };
      history.replaceState(state, '');
      history.pushState(state, '', link.hash);
      navigate();
    }

    function replaceNode(nodeId, range) {
      const { step } = route.value;
      if (step) {
        if (step.panelNodeId === step.nodeId) step.panelNodeId = nodeId;
        step.nodeId = nodeId;
      }
      history.replaceState(history.state, '', '#nodes?' + new URLSearchParams({ nodeId, range }));
      navigate();
    }

    function navigate() {
      route.value = readRoute();
      if (mqttSections.includes(route.value.section)) mqttOpen.value = true;
      if (route.value.nodeId == null) maintenanceOpen.value = false;
      menuOpen.value = false;
      window.scrollTo(0, 0);
      const { section, nodeId, step } = route.value;
      afterUpdate(() => {
        main.value?.focus({ preventScroll: true });
        if (nodeId == null && section.id === 'nodes' && step?.source === 'nodes') inventory.value?.restore(step);
      });
    }
    function closeMenu(event) {
      if (event.key !== 'Escape' || !menuOpen.value) return;
      event.preventDefault();
      menuOpen.value = false;
      menuButton.value?.focus();
    }
    function resetMenu() {
      menuOpen.value = false;
    }
    whenMounted(() => {
      window.addEventListener('hashchange', navigate);
      window.addEventListener('keydown', closeMenu, true);
      mobile.addEventListener('change', resetMenu);
      main.value?.focus({ preventScroll: true });
    });
    whenRemoved(() => {
      steps.clear();
      window.removeEventListener('hashchange', navigate);
      window.removeEventListener('keydown', closeMenu, true);
      mobile.removeEventListener('change', resetMenu);
    });

    function navLink(section, label = section.title) {
      return ui('a', {
        href: '#' + section.id,
        'aria-label': section.title,
        'aria-current': current.value.id === section.id ? 'page' : undefined,
        onClick: () => {
          menuOpen.value = false;
          if (current.value.id === section.id) main.value?.focus({ preventScroll: true });
        },
      }, [
        ui('span', { class: 'nav-icon' }, icon(section.id === 'mqtt' ? 'mqtt-overview' : section.id)),
        ui('span', { class: 'nav-label' }, collapsed.value ? section.title : label),
      ]);
    }

    function mqttNavigation() {
      return ui('div', { class: 'mqtt-nav' }, [
        ui('button', { class: 'mqtt-nav-toggle', type: 'button',
          'aria-controls': 'mqtt-nav-pages', 'aria-expanded': mqttOpen.value,
          onClick: () => { mqttOpen.value = !mqttOpen.value; } }, [
          ui('span', { class: 'nav-icon' }, icon('mqtt')),
          ui('span', { class: 'nav-label' }, 'MQTT'),
          ui('span', { class: 'nav-chevron', 'aria-hidden': 'true' }, mqttOpen.value ? '⌃' : '⌄'),
        ]),
        ui('div', { id: 'mqtt-nav-pages', class: 'mqtt-nav-pages', hidden: !mqttOpen.value },
          mqttSections.map(section => navLink(section, section.label))),
      ]);
    }

    function sectionContent() {
      switch (current.value.id) {
        case 'overview':
          return ui(OverviewView, { restore: route.value.step, onUnauthorized: unauthorized });
        case 'clusters':
          return ui(ClustersView, { onUnauthorized: unauthorized });
        case 'nodes':
          return route.value.nodeId == null ? ui('approok-node-inventory', { bind: inventory, class: 'data-page', onUnauthorized: unauthorized })
            : ui(NodeTimelineView, { key: route.value.nodeId, nodeId: route.value.nodeId,
              returnTo: route.value.step?.source, onReplaceNode: replaceNode,
              maintenanceOpen: maintenanceOpen.value,
              onToggleMaintenance: open => { maintenanceOpen.value = open; },
              onUnauthorized: unauthorized,
            });
        case 'caches':
          return ui(CachesView, { cacheId: route.value.resourceId, onUnauthorized: unauthorized });
        case 'queues':
          return ui(QueuesView, { selected: route.value.resourceId, onUnauthorized: unauthorized });
        case 'http-servers':
          return ui(HttpServersView, { serverId: route.value.resourceId, onUnauthorized: unauthorized });
        case 'tcp-servers':
          return ui(TcpServersView, { serverId: route.value.resourceId, onUnauthorized: unauthorized });
        case 'stream':
          return ui(StreamView, { page: route.value.resourceId, onUnauthorized: unauthorized });
        case 'consumers':
          return ui(ConsumersView, { selected: route.value.topic, onUnauthorized: unauthorized });
        case 'traffic':
          return ui(TrafficView, { onUnauthorized: unauthorized });
        case 'mqtt':
        case 'mqtt-brokers':
        case 'mqtt-flow':
          return ui(MqttView, { view: current.value.id, brokerId: route.value.resourceId, onUnauthorized: unauthorized });
        case 'telemetry-health':
          return ui(TelemetryHealthView, { onUnauthorized: unauthorized });
        default:
          return ui('div', { class: 'empty-section' }, [
            ui('p', current.value.description),
            ui('p', 'This view is awaiting its management API integration.'),
            ui('a', { href: '#overview' }, 'Back to overview'),
          ]);
      }
    }

    return () => ui('div', { class: ['console', { 'is-collapsed': collapsed.value }] }, [
      ui('a', { class: 'skip-link', href: '#workspace', onClick: event => {
        event.preventDefault();
        main.value?.focus();
      } }, 'Skip to content'),
      ui('aside', { class: 'sidebar' }, [
        ui('div', { class: 'sidebar-header' }, [
          brand(),
          ui('button', {
            type: 'button', class: 'text-button collapse-button',
            'aria-label': collapsed.value ? 'Expand menu' : 'Collapse menu',
            'aria-expanded': !collapsed.value, 'aria-controls': 'management-nav',
            onClick: () => { collapsed.value = !collapsed.value; },
          }, icon(collapsed.value ? 'expand' : 'collapse')),
          ui('button', {
            type: 'button', class: 'text-button menu-button', bind: menuButton,
            'aria-expanded': menuOpen.value, 'aria-controls': 'management-nav',
            onClick: () => { menuOpen.value = !menuOpen.value; },
          }, menuOpen.value ? 'Close menu' : 'Menu'),
        ]),
        ui('nav', {
          id: 'management-nav', class: ['navigation', { 'is-open': menuOpen.value }],
          'aria-label': 'Management',
        }, [
          navLink(overview),
          ...groups.map(group => ui('div', { class: 'nav-group' }, [
            ui('p', group.title),
            ...group.sections.map(section => navLink(section)),
            group.mqtt && mqttNavigation(),
          ])),
        ]),
      ]),
      ui('div', { class: 'workspace' }, [
        ui('header', { class: 'console-header' }, [
          ui('span', { class: 'console-title' }, 'Management console'),
          ui(ThemePicker),
          ui('div', { class: 'account' }, [
            ui('span', { class: 'account-name', title: props.userName }, props.userName),
            ui('button', { type: 'button', class: 'text-button', onClick: () => emit('sign-out') }, 'Sign out'),
          ]),
        ]),
        ui('main', { id: 'workspace', bind: main, tabindex: '-1', class: 'console-content', onClick: followNode }, [
          route.value.nodeId == null && (['overview', 'nodes'].includes(current.value.id)
            ? ui('h1', { class: 'compact-heading' }, current.value.title) : pageBanner(current.value)),
          sectionContent(),
        ]),
      ]),
    ]);
  },
};

mountUi(document.getElementById('app'), {
  initialize() {
    const userName = cell(null);
    const notice = cell('');

    function signOut(message = '') {
      clearManagementCredentials();
      userName.value = null;
      notice.value = message;
      afterUpdate(() => document.getElementById('username')?.focus());
    }

    return () => userName.value
      ? ui(ConsoleView, {
          userName: userName.value,
          onSignOut: signOut,
          onUnauthorized: () => signOut('Your management credentials are no longer accepted. Sign in again.'),
        })
      : ui(LoginView, {
          notice: notice.value,
          onAuthenticated: value => { userName.value = value; notice.value = ''; },
        });
  },
});
