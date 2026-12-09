import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import test from 'node:test'

// Use Vite's existing esbuild dependency; no browser or extra test framework.
const { build } = createRequire(import.meta.resolve('vite/package.json'))('esbuild')
const bundled = await build({
  stdin: {
    contents: `export * from './src/auth/gitcodeStorage'; export * from './src/auth/logoutFlow'; export * from './src/api/auth'; export * from './src/identity_extensions/providers'; export { getCsrfToken } from './src/api/client'`,
    resolveDir: resolve('.'),
    loader: 'ts',
  },
  bundle: true,
  write: false,
  platform: 'node',
  format: 'esm',
  alias: { '@': resolve('src') },
  plugins: [{
    name: 'http-fixture',
    setup(builder) {
      builder.onResolve({ filter: /^axios$/ }, () => ({ path: 'axios', namespace: 'fixture' }))
      builder.onResolve({ filter: /^(?:\.\/config|\.\.\/api\/config)$/ }, () => ({ path: 'config', namespace: 'fixture' }))
      builder.onLoad({ filter: /.*/, namespace: 'fixture' }, ({ path }) => ({
        contents: path === 'config'
          ? `export const API_CONFIG = { BASE_URL: '/api/v1', TIMEOUT: 1000, HEADERS: {} }`
          : `export default {
              async post(url, body, config) {
                globalThis.httpCalls.push({url, body, config});
                if (url.endsWith('/auth/logout')) {
                  return {data: {code: 200, message: 'ok', data: {}}};
                }
                const provider = url.split('/').at(-2);
                // 会话层改造后响应不再包含 access_token。
                return {data: {code: 200, data: {provider, user: {id: 'u', login: 'alice', name: 'Alice'}}}};
              },
              async get(url, config) {
                globalThis.httpCalls.push({url, config});
                const extra = globalThis.authMeExtra || {};
                return {data: {code: 200, data: {id: 'u', login: 'alice', name: 'Alice', ...extra}}};
              }
            }`,
      }))
    },
  }],
})
const auth = await import(`data:text/javascript;base64,${Buffer.from(bundled.outputFiles[0].text).toString('base64')}`)

test('built-in and configured extension providers share the existing OAuth routes', async () => {
  globalThis.httpCalls = []
  for (const provider of ['gitcode', 'github', 'agentos', 'keycloak', 'future-idp']) {
    assert.equal(auth.getOAuthStartUrl(provider), `/api/v1/auth/oauth/${provider}/start`)
    const result = await auth.exchangeOAuthSession(provider, 'pending-session')
    assert.equal(result.provider, provider)
    assert.equal(result.user.id, 'u')
    assert.equal(result.access_token, undefined)
    assert.equal(globalThis.httpCalls.at(-1).url, `/api/v1/auth/oauth/${provider}/session`)
    assert.equal(globalThis.httpCalls.at(-1).config.withCredentials, true)
    assert.deepEqual(auth.parseOAuthPending(auth.stringifyOAuthPending({provider, session: 'pending-session'})),
      {provider, session: 'pending-session'})
    await auth.fetchOAuthMe()
    assert.equal(globalThis.httpCalls.at(-1).config.withCredentials, true)
    assert.equal(globalThis.httpCalls.at(-1).config.headers.Authorization, undefined)
  }
})

test('refresh preserves configured extension ID and logout clears the existing session keys', () => {
  const values = new Map()
  globalThis.sessionStorage = {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key),
  }
  assert.equal(auth.getStoredOAuthProvider(), 'gitcode')
  for (const provider of ['gitcode', 'github', 'agentos', 'keycloak']) {
    auth.setOAuthSession({id: 'u', login: 'alice', name: 'Alice'}, provider)
    assert.equal(auth.getStoredOAuthProvider(), provider)
    assert.equal(auth.getStoredOAuthUser().login, 'alice')
    // 旧第三方 token 键必须被清理，不能残留。
    assert.equal(values.get('marketplace_oauth_access_token'), undefined)
  }
  auth.clearOAuthSession()
  assert.equal(auth.getStoredOAuthUser(), null)
  assert.equal(auth.getStoredOAuthProvider(), 'gitcode')
  assert.equal(auth.parseOAuthPending('{"provider":"../bad","session":"s"}'), null)
})

test('logout calls the server endpoint with credentials and CSRF header', async () => {
  globalThis.httpCalls = []
  globalThis.document = { cookie: 'skillhub_csrf=csrf-abc' }
  try {
    await auth.logoutOAuthSession()
  } finally {
    delete globalThis.document
  }
  const call = globalThis.httpCalls.at(-1)
  assert.equal(call.url, '/api/v1/auth/logout')
  assert.equal(call.config.withCredentials, true)
  assert.equal(call.config.headers['X-CSRF-Token'], 'csrf-abc')
})

test('logout keeps local login state on failure and clears it after a successful retry', async () => {
  let isAuthenticated = true
  let calls = 0

  // 两次都失败：重试一次后仍失败，本地登录态必须保持。
  let result = await auth.logoutWithRetry(async () => {
    calls += 1
    throw new Error('network down')
  })
  if (result.ok) isAuthenticated = false
  assert.equal(calls, 2)
  assert.equal(result.ok, false)
  assert.equal(isAuthenticated, true)

  // 首次失败、重试成功：只有成功才清除本地登录态。
  calls = 0
  result = await auth.logoutWithRetry(async () => {
    calls += 1
    if (calls === 1) throw new Error('transient')
  })
  if (result.ok) isAuthenticated = false
  assert.equal(calls, 2)
  assert.equal(result.ok, true)
  assert.equal(isAuthenticated, false)
})

test('auth/me provides the CSRF cookie name instead of hardcoding it', async () => {
  globalThis.httpCalls = []
  globalThis.authMeExtra = {csrf_cookie_name: 'custom_csrf'}
  globalThis.document = {cookie: 'custom_csrf=custom-token'}
  try {
    await auth.fetchOAuthMe()
    assert.equal(auth.getCsrfToken(), 'custom-token')
  } finally {
    delete globalThis.authMeExtra
    delete globalThis.document
  }
})

test('extension callback handling leaves built-in selection and fallback to the original flow', () => {
  for (const provider of ['gitcode', 'github', 'agentos']) {
    assert.equal(auth.isExtensionProvider(provider), false)
    assert.equal(auth.resolveExtensionCallbackProvider(provider, 'keycloak'), null)
    assert.equal(auth.resolveExtensionCallbackProvider('', provider), null)
    assert.equal(auth.resolveExtensionCallbackProvider('../invalid', provider), null)
  }
  assert.equal(auth.resolveExtensionCallbackProvider('keycloak', 'github'), 'keycloak')
  assert.equal(auth.resolveExtensionCallbackProvider('', 'keycloak'), 'keycloak')
  assert.equal(auth.resolveExtensionCallbackProvider('../invalid', null), null)
})
