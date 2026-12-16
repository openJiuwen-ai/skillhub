import assert from 'node:assert/strict'
import { createRequire } from 'node:module'
import { resolve } from 'node:path'
import test from 'node:test'

// Use Vite's existing esbuild dependency; no browser or extra test framework.
const { build } = createRequire(import.meta.resolve('vite/package.json'))('esbuild')
const bundled = await build({
  stdin: {
    contents: `export * from './src/auth/identityCenter'`,
    resolveDir: resolve('.'),
    loader: 'ts',
  },
  bundle: true,
  write: false,
  platform: 'node',
  format: 'esm',
  alias: { '@': resolve('src') },
})
const moduleText = bundled.outputFiles[0].text
const moduleUrl = new URL(`data:text/javascript;base64,${Buffer.from(moduleText).toString('base64')}`)
const {
  clearIdentityCenterCookie,
  getIdentityCenterToken,
  getIdentityTokenExp,
  isIdentityTokenExpired,
  resolveInitialIdentityToken,
  shouldClearIdentityCenterCookie,
} = await import(moduleUrl)

function b64url(input) {
  return Buffer.from(input).toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/g, '')
}

function encodeJwt(expSeconds) {
  const now = Math.floor(Date.now() / 1000)
  const header = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }))
  const payload = b64url(JSON.stringify({ sub: 'fuser_abc', exp: expSeconds ?? now + 300, iat: now }))
  return `${header}.${payload}.${b64url('fake-signature')}`
}

function withCookie(cookie, fn) {
  const original = globalThis.document
  globalThis.document = { cookie }
  try {
    return fn()
  } finally {
    globalThis.document = original
  }
}

test('reads and URL-decodes the identity cookie', () => {
  // A JWT with padding would be URL-encoded to %3D etc.; the reader must decode.
  const padded = encodeJwt().replace(/\.$/, '=')
  withCookie(`other=1; openjiuwen_user_access_token=${encodeURIComponent(padded)}`, () => {
    assert.equal(getIdentityCenterToken(), padded)
    assert.ok(!getIdentityCenterToken()?.includes('%'))
  })
})

test('exp claim is parsed from the JWT payload', () => {
  const exp = Math.floor(Date.now() / 1000) + 300
  assert.equal(getIdentityTokenExp(encodeJwt(exp)), exp)
  assert.equal(getIdentityTokenExp('not-a-jwt'), null)
})

test('expired identity cookie is detected with clock skew', () => {
  const past = Math.floor(Date.now() / 1000) - 120
  assert.equal(isIdentityTokenExpired(encodeJwt(past)), true)
  assert.equal(isIdentityTokenExpired(encodeJwt(undefined)), false)
})

test('resolveInitialIdentityToken prefers a valid identity cookie (dual-session alignment)', () => {
  // Both a valid identity cookie and a vendor session may exist during migration;
  // the first-frame token must be the identity one so the front-end identity
  // (fuser_*) matches what the API backend sees.
  withCookie(`openjiuwen_user_access_token=${encodeURIComponent(encodeJwt())}`, () => {
    assert.ok(resolveInitialIdentityToken()?.startsWith('eyJ'))
  })
})

test('resolveInitialIdentityToken ignores an expired identity cookie (vendor fallback)', () => {
  const past = Math.floor(Date.now() / 1000) - 120
  withCookie(`openjiuwen_user_access_token=${encodeURIComponent(encodeJwt(past))}`, () => {
    assert.equal(resolveInitialIdentityToken(), null)
  })
})

test('resolveInitialIdentityToken is null without a cookie', () => {
  withCookie('other=1', () => {
    assert.equal(resolveInitialIdentityToken(), null)
  })
})

test('clearIdentityCenterCookie removes the SSO cookie', () => {
  withCookie(`openjiuwen_user_access_token=${encodeURIComponent(encodeJwt())}`, () => {
    clearIdentityCenterCookie()
    assert.match(globalThis.document.cookie, /openjiuwen_user_access_token=;/)
  })
})

test('only 401/403 /auth/me failures invalidate the SSO cookie', () => {
  // Invalid credential → drop the cookie.
  assert.equal(shouldClearIdentityCenterCookie(401), true)
  assert.equal(shouldClearIdentityCenterCookie(403), true)
  // Transient network error (no status), timeout or upstream 5xx → keep it.
  assert.equal(shouldClearIdentityCenterCookie(undefined), false)
  assert.equal(shouldClearIdentityCenterCookie(500), false)
  assert.equal(shouldClearIdentityCenterCookie(503), false)
  assert.equal(shouldClearIdentityCenterCookie(0), false)
})
