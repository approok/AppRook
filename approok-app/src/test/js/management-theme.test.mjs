import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const ui = new URL('../../../resources/com/approok/app/management-ui/', import.meta.url);
const notices = new URL('../../../../THIRD_PARTY_NOTICES.md', import.meta.url);
const storageKey = 'approok.management.theme.v1';
const otherKey = 'unrelated-preference';
const fontGroups = [
  ['Space Grotesk', 'space-grotesk-latin-wght-normal.woff2', 'space-grotesk-latin-ext-wght-normal.woff2'],
  ['Space Mono', 'space-mono-latin-400-normal.woff2', 'space-mono-latin-ext-400-normal.woff2'],
  ['Space Mono', 'space-mono-latin-700-normal.woff2', 'space-mono-latin-ext-700-normal.woff2'],
];

function readUi(name) {
  const file = new URL(name, ui);
  assert.ok(existsSync(file), 'Missing console resource ' + name);
  return readFileSync(file, 'utf8');
}

function bootstrap({ stored, system = 'dark', blocked } = {}) {
  const reads = new Set();
  const values = new Map([[otherKey, 'retained']]);
  if (stored !== undefined) values.set(storageKey, stored);
  const storage = {
    getItem(key) {
      reads.add(key);
      if (blocked === 'read') throw new DOMException('Storage read denied', 'SecurityError');
      return values.get(key) ?? null;
    },
    setItem(key, value) { values.set(key, String(value)); },
    removeItem(key) { values.delete(key); },
    clear() { values.clear(); },
  };

  const attributes = new Map();
  const classes = new Set();
  const root = {
    dataset: {},
    classList: {
      add(...names) { for (const name of names) classes.add(name); },
      remove(...names) { for (const name of names) classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, force = !classes.has(name)) {
        if (force) classes.add(name);
        else classes.delete(name);
        return force;
      },
    },
    style: {
      setProperty(name, value) { this[name] = value; },
      removeProperty(name) { delete this[name]; },
    },
    setAttribute(name, value) { attributes.set(name, String(value)); },
    getAttribute(name) { return attributes.get(name) ?? null; },
    hasAttribute(name) { return attributes.has(name); },
    removeAttribute(name) { attributes.delete(name); },
  };
  const events = new EventTarget();
  const browser = {
    document: { documentElement: root },
    get localStorage() {
      if (blocked === 'access') throw new DOMException('Storage access denied', 'SecurityError');
      return storage;
    },
    matchMedia(query) {
      const scheme = query.match(/prefers-color-scheme\s*:\s*(light|dark)/)?.[1];
      return Object.assign(new EventTarget(), { media: query, matches: system === scheme });
    },
    addEventListener: events.addEventListener.bind(events),
    removeEventListener: events.removeEventListener.bind(events),
    dispatchEvent: events.dispatchEvent.bind(events),
    Event,
    EventTarget,
    CustomEvent,
  };
  browser.window = browser;
  runInNewContext(readUi('management-theme.js'), browser, { filename: 'management-theme.js', timeout: 1000 });

  const { setProperty, removeProperty, ...style } = root.style;
  return {
    appearance: {
      attributes: [...attributes].sort(),
      classes: [...classes].sort(),
      className: root.className,
      dataset: root.dataset,
      style,
    },
    readKeys: [...reads],
    values,
  };
}

test('the first paint applies each stored theme independently of the system scheme', () => {
  const system = bootstrap().appearance;
  const light = bootstrap({ stored: 'light', system: 'dark' });
  const dark = bootstrap({ stored: 'dark', system: 'light' });

  assert.notDeepEqual(light.appearance, system);
  assert.notDeepEqual(dark.appearance, system);
  assert.notDeepEqual(light.appearance, dark.appearance);
  for (const [mode, result] of [['light', light], ['dark', dark]]) {
    assert.deepEqual(result.appearance, bootstrap({ stored: mode, system: mode }).appearance);
    assert.deepEqual(result.readKeys, [storageKey]);
    assert.deepEqual(result.values, new Map([[otherKey, 'retained'], [storageKey, mode]]));
  }
});

test('invalid stored values use the same first paint as a clean profile', () => {
  const system = bootstrap().appearance;
  for (const stored of ['invalid', 'DARK']) {
    const result = bootstrap({ stored });
    assert.deepEqual(result.appearance, system);
    assert.equal(result.values.get(otherKey), 'retained');
  }
});

test('blocked storage access and reads allow the first paint to follow the system', () => {
  const system = bootstrap().appearance;
  for (const blocked of ['access', 'read']) {
    const result = bootstrap({ stored: 'light', blocked });
    assert.deepEqual(result.appearance, system);
    assert.equal(result.values.get(otherKey), 'retained');
  }
});

test('the console runs its local classic theme script before the stylesheet and app module', () => {
  const html = readUi('index.html');
  const bootstrapTag = /<script\b[^>]*\bsrc\s*=\s*["'](?:\.\/|\/mgt\/ui\/)?management-theme\.js["'][^>]*>/i.exec(html);
  const stylesheet = /<link\b[^>]*\bhref\s*=\s*["'](?:\.\/|\/mgt\/ui\/)?styles\.css["'][^>]*>/i.exec(html);
  const app = /<script\b[^>]*\bsrc\s*=\s*["'](?:\.\/|\/mgt\/ui\/)?app\.js["'][^>]*>/i.exec(html);
  assert.ok(bootstrapTag, 'The console must load its local theme script');
  assert.ok(stylesheet && app, 'The console must load its local styles and entry point');
  assert.doesNotMatch(bootstrapTag[0], /\s(?:async\b|defer\b|type\s*=\s*["']module["'])/i);
  assert.ok(bootstrapTag.index < stylesheet.index, 'Theme must be set before the stylesheet');
  assert.ok(bootstrapTag.index < app.index, 'Theme must be set before the app module');
  const scheme = /<meta\b[^>]*\bname\s*=\s*["']color-scheme["'][^>]*>/i.exec(html);
  assert.ok(scheme, 'The console must declare the supported color schemes');
  assert.match(scheme[0], /\bcontent\s*=\s*["'](?:light\s+dark|dark\s+light)["']/i);
});

test('Management defines its palette and follows the system color scheme', () => {
  const css = readUi('styles.css');
  assert.ok(/@media[^{]*\(\s*prefers-color-scheme\s*:\s*(?:light|dark)\s*\)/i.test(css),
    'Management styles must follow the system color scheme');
  for (const [color, value] of [['brand', 'cb3930'], ['brand hover', 'a52d26'], ['ink', '171717'],
    ['light surface', '(?:fff|ffffff)']]) {
    const token = new RegExp('--[\\w-]+\\s*:\\s*#' + value + '\\b', 'i');
    assert.ok(token.test(css), 'Missing CSS color token for ' + color);
  }
});

test('the Latin and Latin Extended font faces use local WOFF2 resources and swap', () => {
  const css = readUi('styles.css');
  const faces = [...css.matchAll(/@font-face\s*\{([^}]+)}/gi)].map(match => match[1]);
  const stylesheet = new URL('https://management.example.invalid/mgt/ui/styles.css');
  for (const [family, latin, extended] of fontGroups) {
    const [latinFace, extendedFace] = [latin, extended].map(name => {
      const face = faces.find(rule => rule.includes(name));
      assert.ok(face, 'No font face uses ' + name);
      const fontFamily = /font-family\s*:\s*([^;]+)/i.exec(face)?.[1].trim().replace(/^['"]|['"]$/g, '');
      assert.ok(fontFamily, 'Missing font family for ' + name);
      assert.match(face, /font-display\s*:\s*swap\b/i);
      const sources = [...face.matchAll(/url\(\s*["']?([^"')\s]+)["']?\s*\)/gi)]
        .map(match => new URL(match[1], stylesheet));
      assert.ok(sources.some(source => source.pathname === '/mgt/ui/' + name), name);
      assert.ok(sources.every(source => source.origin === stylesheet.origin), 'Non-local font source for ' + name);
      const range = /unicode-range\s*:\s*([^;}]+)/i.exec(face);
      assert.ok(range, 'Missing Unicode range for ' + name);
      return { family: fontFamily, range: range[1].replace(/\s/g, '').toUpperCase() };
    });
    assert.equal(latinFace.family, extendedFace.family, family + ' subsets must use the same family');
    assert.notEqual(latinFace.range, extendedFace.range, family + ' subsets must declare distinct ranges');
  }
});

test('third-party notices identify the bundled font sources, version and copyright', () => {
  const sections = readFileSync(notices, 'utf8').split(/\r?\n(?=##\s)/);
  for (const source of ['@fontsource-variable/space-grotesk', '@fontsource/space-mono']) {
    const section = sections.find(text => text.includes(source) && /\b5\.3\.1\b/.test(text));
    assert.ok(section, 'Missing version 5.3.1 source notice for ' + source);
    assert.match(section, /copyright|\u00a9/i, 'Missing copyright notice for ' + source);
  }
});
