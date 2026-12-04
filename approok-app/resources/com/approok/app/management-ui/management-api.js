const assetUrl = new URL(import.meta.url);
assetUrl.pathname = assetUrl.pathname.replace(/\/{2,}/g, '/');
const apiRoot = new URL('../', assetUrl);
let authorization = null;

function send(path, options, credential) {
  const url = new URL(path, apiRoot);
  if (url.origin !== apiRoot.origin || !url.pathname.startsWith(apiRoot.pathname)) {
    throw new TypeError('Management requests must stay within the management API root.');
  }

  const headers = new Headers(options.headers);
  if (credential) {
    headers.set('Authorization', credential);
  } else {
    headers.delete('Authorization');
  }
  const timeout = AbortSignal.timeout(12_000);
  return fetch(url, {
    ...options,
    cache: 'no-store',
    credentials: 'omit',
    redirect: 'error',
    signal: options.signal ? AbortSignal.any([timeout, options.signal]) : timeout,
    headers,
  });
}

export async function authenticate(userName, password) {
  const bytes = new TextEncoder().encode(userName + ':' + password);
  let binary = '';
  for (const byte of bytes) binary += String.fromCharCode(byte);
  const candidate = 'Basic ' + btoa(binary);

  const response = await send('ui/session', { method: 'POST' }, candidate);
  if (response.status === 204) authorization = candidate;
  return response;
}

export function requestManagement(path, options = {}) {
  return send(path, options, authorization);
}

export function clearManagementCredentials() {
  authorization = null;
}
