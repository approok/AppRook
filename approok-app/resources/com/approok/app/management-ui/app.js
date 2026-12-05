import { afterUpdate, cell, mountUi, selectValue, ui, whenMounted, whenRemoved } from './management-dom.js';
import { authenticate, clearManagementCredentials } from './management-api.js';
import { ClustersView } from './cluster-node-views.js';
import './nodes-inventory.js';
import { NodeTimelineView } from './node-timeline-view.js';
import { decorativeTopology, pageBanner } from './management-view.js';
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
const managementCapabilities = [
  ['Clusters & nodes', 'Map connections and check node health.'],
  ['HTTP & TCP servers', 'Track listeners, traffic, and errors.'],
  ['Caches & queues', 'Inspect cache placement, queue depth, and worker activity.'],
  ['EventBus consumers', 'See message rates and handler timings by topic.'],
];

function brand() {
  return ui('div', { class: 'brand' }, [
    ui('span', { class: 'brand-mark', 'aria-hidden': 'true' }),
    ui('span', { class: 'brand-text' }, ['AppRook', ui('span', 'Management')]),
  ]);
}

function loginIntro() {
  return ui('aside', { class: 'login-intro', 'aria-label': 'AppRook Management' }, [
    brand(),
    ui('div', { class: 'login-overview' }, [
      ui('div', { class: 'login-hero' }, [
        ui('h2', ['See your cluster. ', ui('span', 'Follow the traffic.')]),
        decorativeTopology(),
      ]),
      ui('ul', { class: 'login-capabilities', 'aria-label': 'Management capabilities', role: 'list' },
        managementCapabilities.map(([title, description]) => ui('li', { key: title }, [
          ui('strong', title),
          ui('p', description),
        ]))),
    ]),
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

    return () => ui('main', { class: 'login' }, [
      loginIntro(),
      ui('section', { class: 'login-panel', 'aria-labelledby': 'sign-in-heading' }, [
        ui('div', { class: 'login-card' }, [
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
    const menuOpen = cell(false);
    function readRoute() {
      const [id, query] = location.hash.slice(1).split('?', 2);
      const params = new URLSearchParams(query);
      return {
        section: sections.find(section => section.id === id) ?? overview,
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

    function navigate() {
      route.value = readRoute();
      if (mqttSections.includes(route.value.section)) mqttOpen.value = true;
      if (route.value.nodeId == null) maintenanceOpen.value = false;
      menuOpen.value = false;
      window.scrollTo(0, 0);
      main.value?.focus({ preventScroll: true });
    }
    whenMounted(() => {
      window.addEventListener('hashchange', navigate);
      main.value?.focus({ preventScroll: true });
    });
    whenRemoved(() => window.removeEventListener('hashchange', navigate));

    function navLink(section, label = section.title, onSelect) {
      return ui('a', {
        href: '#' + section.id,
        'aria-current': current.value.id === section.id ? 'page' : undefined,
        onClick: () => {
          onSelect?.();
          menuOpen.value = false;
          if (current.value.id === section.id) main.value?.focus({ preventScroll: true });
        },
      }, label);
    }

    function mqttNavigation() {
      return ui('div', { class: 'mqtt-nav' }, [
        ui('div', { class: 'mqtt-nav-heading' }, [
          navLink(mqttSections[0], 'MQTT', () => { mqttOpen.value = true; }),
          ui('button', { class: 'mqtt-nav-toggle', type: 'button', 'aria-label': 'MQTT pages',
            'aria-controls': 'mqtt-nav-pages', 'aria-expanded': mqttOpen.value,
            onClick: () => { mqttOpen.value = !mqttOpen.value; } },
          ui('span', { 'aria-hidden': 'true' }, mqttOpen.value ? '⌃' : '⌄')),
        ]),
        ui('div', { id: 'mqtt-nav-pages', class: 'mqtt-nav-pages', hidden: !mqttOpen.value },
          mqttSections.map(section => navLink(section, section.label))),
      ]);
    }

    function sectionContent() {
      switch (current.value.id) {
        case 'overview':
          return ui(OverviewView, { onUnauthorized: unauthorized });
        case 'clusters':
          return ui(ClustersView, { onUnauthorized: unauthorized });
        case 'nodes':
          return route.value.nodeId == null ? ui('approok-node-inventory', { class: 'data-page', onUnauthorized: unauthorized })
            : ui(NodeTimelineView, { key: route.value.nodeId, nodeId: route.value.nodeId,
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

    return () => ui('div', { class: 'console' }, [
      ui('a', { class: 'skip-link', href: '#workspace', onClick: event => {
        event.preventDefault();
        main.value?.focus();
      } }, 'Skip to content'),
      ui('aside', { class: 'sidebar' }, [
        ui('div', { class: 'sidebar-header' }, [
          brand(),
          ui('button', {
            type: 'button', class: 'text-button menu-button',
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
          ui('div', { class: 'account' }, [
            ui('span', { class: 'account-name', title: props.userName }, props.userName),
            ui('button', { type: 'button', class: 'text-button', onClick: () => emit('sign-out') }, 'Sign out'),
          ]),
        ]),
        ui('main', { id: 'workspace', bind: main, tabindex: '-1', class: 'console-content' }, [
          route.value.nodeId == null && pageBanner(current.value),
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
