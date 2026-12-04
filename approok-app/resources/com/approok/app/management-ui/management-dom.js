// Local DOM and state bindings for the embedded console. Views own their effects and
// requests. Leaving a view disposes them before another view can use the same route.
let viewBeingBuilt;
let tracking;
const updates = new Set();
const afterUpdates = new Set();
let scheduled = false;

function enqueue(job, after = false) {
  (after ? afterUpdates : updates).add(job);
  if (scheduled) return;
  scheduled = true;
  queueMicrotask(flush);
}

function flush() {
  try {
    while (updates.size || afterUpdates.size) {
      while (updates.size) {
        const job = updates.values().next().value;
        updates.delete(job);
        job();
      }
      const completed = [...afterUpdates];
      afterUpdates.clear();
      for (const job of completed) job();
    }
  } finally {
    scheduled = false;
    if (updates.size || afterUpdates.size) {
      scheduled = true;
      queueMicrotask(flush);
    }
  }
}

export function afterUpdate(callback) {
  enqueue(callback, true);
}

function effect(read, invalidate) {
  const dependencies = new Set();
  let active = true;
  const subscription = {
    invalidate,
    track(source) {
      dependencies.add(source);
      source.add(subscription);
    },
  };

  function clear() {
    for (const source of dependencies) source.delete(subscription);
    dependencies.clear();
  }

  function stop() {
    active = false;
    clear();
  }

  viewBeingBuilt?.dispose.push(stop);
  return () => {
    if (!active) return;
    clear();
    const previous = tracking;
    tracking = subscription;
    try {
      return read();
    } finally {
      tracking = previous;
    }
  };
}

function notify(source) {
  if (!source) return;
  for (const subscription of [...source]) {
    if (subscription !== tracking) subscription.invalidate();
  }
}

export function cell(initial) {
  const listeners = new Set();
  let value = initial;
  return {
    get value() {
      tracking?.track(listeners);
      return value;
    },
    set value(next) {
      if (Object.is(value, next)) return;
      value = next;
      notify(listeners);
    },
  };
}

export function mutable(fields) {
  const listeners = new Map();
  const shape = new Set();
  function field(key) {
    if (!listeners.has(key)) listeners.set(key, new Set());
    return listeners.get(key);
  }
  return new Proxy(fields, {
    get(target, key, receiver) {
      if (tracking) tracking.track(field(key));
      return Reflect.get(target, key, receiver);
    },
    set(target, key, value, receiver) {
      const present = Object.hasOwn(target, key);
      const changed = !present || !Object.is(target[key], value);
      if (!Reflect.set(target, key, value, receiver)) return false;
      if (changed) notify(listeners.get(key));
      if (!present) notify(shape);
      return true;
    },
    deleteProperty(target, key) {
      if (!Object.hasOwn(target, key)) return true;
      if (!Reflect.deleteProperty(target, key)) return false;
      notify(listeners.get(key));
      notify(shape);
      return true;
    },
    ownKeys(target) {
      tracking?.track(shape);
      return Reflect.ownKeys(target);
    },
  });
}

export function selectValue(read) {
  const listeners = new Set();
  let dirty = true;
  let result;
  const calculate = effect(read, () => {
    if (dirty) return;
    dirty = true;
    notify(listeners);
  });
  return {
    get value() {
      tracking?.track(listeners);
      if (dirty) {
        result = calculate();
        dirty = false;
      }
      return result;
    },
  };
}

export function onChangeOf(source, callback, { immediate = false, flush: timing } = {}) {
  const multiple = Array.isArray(source);
  const value = entry => typeof entry === 'function' ? entry() : entry.value;
  const read = effect(() => multiple ? source.map(value) : value(source), () => enqueue(run, timing === 'post'));
  let previous = read();
  let cleanup;
  let active = true;

  function changed(next, before) {
    cleanup?.();
    cleanup = undefined;
    const subscriber = tracking;
    tracking = undefined;
    try {
      callback(next, before, dispose => { cleanup = dispose; });
    } finally {
      tracking = subscriber;
    }
  }

  function run() {
    if (!active) return;
    const next = read();
    const differs = multiple ? next.some((entry, index) => !Object.is(entry, previous[index])) : !Object.is(next, previous);
    if (!differs) return;
    const before = previous;
    previous = next;
    changed(next, before);
  }

  viewBeingBuilt?.dispose.push(() => {
    active = false;
    cleanup?.();
  });
  if (immediate) changed(previous, multiple ? [] : undefined);
}

export function whenMounted(callback) {
  viewBeingBuilt.mounted.push(callback);
}

export function whenRemoved(callback) {
  viewBeingBuilt.dispose.push(callback);
}

const description = Symbol('element');
const textNode = Symbol('text');
const placeholder = Symbol('placeholder');
const svgNamespace = 'http://www.w3.org/2000/svg';

export function ui(type, attributes, children) {
  if (arguments.length === 2 && (attributes == null || typeof attributes !== 'object' ||
      Array.isArray(attributes) || attributes[description])) {
    children = attributes;
    attributes = null;
  }
  return { [description]: true, type, attributes: attributes ?? {}, children, key: attributes?.key ?? null };
}

function childrenOf(child, result = []) {
  if (Array.isArray(child)) {
    for (const entry of child) childrenOf(entry, result);
  } else if (child?.[description]) {
    result.push(child);
  } else {
    result.push(child == null || typeof child === 'boolean'
      ? { type: placeholder, key: null }
      : { type: textNode, key: null, text: String(child) });
  }
  return result;
}

function updateChildren(parent, end, current, next, inSvg) {
  const descriptions = childrenOf(next);
  const keyed = new Map();
  for (const old of current) {
    if (old.key != null) {
      if (!keyed.has(old.key)) keyed.set(old.key, new Map());
      keyed.get(old.key).set(old.type, old);
    }
  }
  const used = new Set();
  const previous = descriptions.map(({ key, type }, index) => {
    const candidate = key == null ? current[index] : keyed.get(key)?.get(type);
    if (!candidate || candidate.key !== key || candidate.type !== type || used.has(candidate)) return null;
    used.add(candidate);
    return candidate;
  });
  for (const part of current) {
    if (!used.has(part)) remove(part);
  }
  // Keep the focused range connected. Moving its siblings into place preserves
  // focus and selection without dispatching a new focus event.
  const focused = parent.getRootNode().activeElement;
  const focusedIndex = focused && focused !== parent && parent.contains(focused)
    ? previous.findIndex(part => part && containsNode(part, focused))
    : -1;
  const result = new Array(descriptions.length);
  let anchor = end;
  for (let index = descriptions.length - 1; index >= 0; index--) {
    const spec = descriptions[index];
    const old = previous[index];
    const part = old ? update(old, spec, inSvg) : insert(parent, anchor, spec, inSvg);
    if (index !== focusedIndex && part.last.nextSibling !== anchor) move(parent, part, anchor);
    result[index] = part;
    anchor = part.first;
  }
  return result;
}

function containsNode({ first, last }, element) {
  for (let node = first; node; node = node.nextSibling) {
    if (node.contains(element)) return true;
    if (node === last) break;
  }
  return false;
}

function move(parent, { first, last }, before) {
  const range = document.createDocumentFragment();
  for (let node = first; node;) {
    const next = node.nextSibling;
    range.append(node);
    if (node === last) break;
    node = next;
  }
  parent.insertBefore(range, before);
}

function insert(parent, before, spec, inSvg) {
  const { type, key } = spec;
  if (typeof type === 'object') {
    const first = document.createComment('');
    const last = document.createComment('');
    parent.insertBefore(first, before);
    parent.insertBefore(last, before);
    const part = { type, key, first, last, children: [], dispose: [], mounted: [] };
    const inputs = cell(spec.attributes);
    part.inputs = inputs;
    const props = new Proxy({}, { get: (_, name) => inputs.value[name] ?? type.defaults?.[name] });
    const events = (event, ...arguments_) => {
      const callback = 'on' + event.split('-').map(word => word[0].toUpperCase() + word.slice(1)).join('');
      inputs.value[callback]?.(...arguments_);
    };
    const previousView = viewBeingBuilt;
    viewBeingBuilt = part;
    try {
      const render = type.initialize(props, { emit: events });
      let attached = true;
      const read = effect(render, () => enqueue(paint));
      function paint() {
        if (attached) part.children = updateChildren(parent, last, part.children, read(), inSvg);
      }
      part.dispose.push(() => { attached = false; });
      paint();
      for (const handler of part.mounted) afterUpdate(() => { if (attached) handler(); });
    } finally {
      viewBeingBuilt = previousView;
    }
    return part;
  }

  const element = type === textNode ? document.createTextNode(spec.text)
    : type === placeholder ? document.createComment('')
      : inSvg || spec.type === 'svg' ? document.createElementNS(svgNamespace, type)
        : document.createElement(type);
  const part = { type, key, first: element, last: element, children: [], attributes: {}, listeners: new Map() };
  update(part, spec, inSvg);
  parent.insertBefore(element, before);
  return part;
}

function update(part, spec, inSvg) {
  if (part.inputs) {
    const before = part.inputs.value;
    const entries = Object.entries(spec.attributes);
    if (entries.length !== Object.keys(before).length || entries.some(([key, value]) => !Object.is(before[key], value))) {
      part.inputs.value = spec.attributes;
    }
    return part;
  }
  const element = part.first;
  if (spec.type === textNode) {
    if (element.data !== spec.text) element.data = spec.text;
  } else if (spec.type !== placeholder) {
    attributes(part, spec.attributes);
    if (!customElement(spec.type)) {
      part.children = updateChildren(element, null, part.children, spec.children ?? [], inSvg || spec.type === 'svg');
    }
    if (Object.hasOwn(spec.attributes, 'value') && 'value' in element) {
      const desired = String(spec.attributes.value ?? '');
      if (element.value !== desired) element.value = desired;
    }
    if (part.attributes.bind !== spec.attributes.bind) {
      if (part.attributes.bind?.value === element) part.attributes.bind.value = null;
      if (spec.attributes.bind) spec.attributes.bind.value = element;
    }
    part.attributes = spec.attributes;
  }
  return part;
}

function customElement(tag) {
  return tag.includes('-') && customElements.get(tag);
}

function remove(part) {
  for (const clean of part.dispose ?? []) clean();
  for (const child of part.children) remove(child);
  if (part.attributes?.bind?.value === part.first) part.attributes.bind.value = null;
  part.first.remove();
  if (part.first !== part.last) part.last.remove();
}

const booleanAttributes = new Set(['autofocus', 'checked', 'disabled', 'hidden', 'multiple', 'open', 'readonly', 'required', 'selected']);
function classes(value) {
  if (Array.isArray(value)) return value.map(classes).filter(Boolean).join(' ');
  if (value && typeof value === 'object') return Object.keys(value).filter(key => value[key]).join(' ');
  return value || '';
}

function cssName(name) {
  return name.replace(/[A-Z]/g, letter => '-' + letter.toLowerCase());
}

function attributes(part, incoming) {
  const element = part.first;
  for (const name of new Set([...Object.keys(part.attributes), ...Object.keys(incoming)])) {
    if (name === 'key' || name === 'bind' || (name === 'value' && 'value' in element)) continue;
    const value = incoming[name];
    const before = part.attributes[name];
    if (Object.is(value, before)) continue;
    if (/^on[A-Z]/.test(name)) {
      const event = name.slice(2).toLowerCase();
      const handler = part.listeners.get(event);
      if (handler) element.removeEventListener(event, handler);
      if (typeof value === 'function') {
        element.addEventListener(event, value);
        part.listeners.set(event, value);
      } else {
        part.listeners.delete(event);
      }
    } else if (name === 'style') {
      for (const property of Object.keys(before ?? {})) {
        if (!Object.hasOwn(value ?? {}, property)) element.style.removeProperty(cssName(property));
      }
      for (const [property, setting] of Object.entries(value ?? {})) {
        element.style.setProperty(cssName(property), setting);
      }
    } else if (booleanAttributes.has(name)) {
      element.toggleAttribute(name, Boolean(value) || value === '');
    } else if (value == null) {
      element.removeAttribute(name);
    } else {
      element.setAttribute(name, name === 'class' ? classes(value) : String(value));
    }
  }
}

export function mountUi(host, view) {
  host.replaceChildren();
  insert(host, null, ui(view), false);
}
