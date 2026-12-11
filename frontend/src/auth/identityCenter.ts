// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

/**
 * identity_center browser SSO cookie helpers, shared by the API client and the
 * auth provider. The cookie is set by the identity_center login flow (through
 * the agent-gateway) and its value is the URL-encoded RS256 JWT.
 */

export const IDENTITY_COOKIE_NAME = 'openjiuwen_user_access_token'

function decodeBase64Url(input: string): string {
  let s = input.replace(/-/g, '+').replace(/_/g, '/')
  while (s.length % 4) s += '='
  try {
    return decodeURIComponent(
      atob(s)
        .split('')
        .map(c => '%' + ('00' + c.charCodeAt(0).toString(16)).slice(-2))
        .join(''),
    )
  } catch {
    return atob(s)
  }
}

export function getIdentityCenterToken(): string | null {
  if (typeof document === 'undefined') return null
  const entry = document.cookie
    .split(';')
    .map(part => part.trim())
    .find(part => part.startsWith(`${IDENTITY_COOKIE_NAME}=`))
  if (!entry) return null
  const raw = entry.slice(IDENTITY_COOKIE_NAME.length + 1)
  if (!raw) return null
  try {
    return decodeURIComponent(raw)
  } catch {
    return raw
  }
}

/** exp claim (epoch seconds) of the identity JWT; null when unparseable. */
export function getIdentityTokenExp(token: string): number | null {
  const parts = token.split('.')
  if (parts.length !== 3) return null
  try {
    const payload = JSON.parse(decodeBase64Url(parts[1])) as { exp?: unknown }
    return typeof payload.exp === 'number' && Number.isFinite(payload.exp) ? payload.exp : null
  } catch {
    return null
  }
}

/**
 * Whether the identity JWT has already expired (with a small clock skew).
 * Expired cookies are ignored so they never shadow a valid vendor session.
 */
export function isIdentityTokenExpired(token: string, skewSeconds = 30): boolean {
  const exp = getIdentityTokenExp(token)
  return exp !== null && exp <= Math.floor(Date.now() / 1000) + skewSeconds
}

/**
 * The session token for the first frame: the identity_center cookie when it is
 * present and not expired, otherwise null (the caller then falls back to the
 * vendor session). This keeps the front-end identity aligned with the API side
 * when both sessions exist during migration, and lets protected pages render
 * without a login redirect while /auth/me fills the profile asynchronously.
 */
export function resolveInitialIdentityToken(): string | null {
  const token = getIdentityCenterToken()
  return token !== null && !isIdentityTokenExpired(token) ? token : null
}

/**
 * Whether an /auth/me failure means the SSO cookie itself is invalid.
 *
 * Only 401/403 (invalid/expired credential) warrant dropping the cookie; a
 * transient network error, timeout or upstream 5xx must keep the shared SSO
 * cookie so the next request/load can retry instead of signing the user out.
 */
export function shouldClearIdentityCenterCookie(status: number | undefined): boolean {
  return status === 401 || status === 403
}

/**
 * Best-effort removal of the SSO cookie. The cookie name, path and (optional)
 * domain must match what the login flow set; the common case is path=/ without
 * an explicit Domain attribute, which this covers.
 */
export function clearIdentityCenterCookie(): void {
  if (typeof document === 'undefined') return
  document.cookie = `${IDENTITY_COOKIE_NAME}=; Max-Age=0; Path=/; SameSite=Lax`
}
