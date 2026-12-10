// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import axios from 'axios'
import { API_CONFIG } from './config'
import { getCsrfToken, setCsrfCookieName } from './client'
import type { OAuthProvider, OAuthUser } from '@/auth/gitcodeStorage'
import { isExtensionProvider } from '@/identity_extensions/providers'

/** 避免 StrictMode 下重复兑换；统一支持 gitcode / github */
export const OAUTH_PENDING_KEY = '__marketplace_oauth_pending'
export const OAUTH_ACTIVE_PROVIDER_KEY = '__marketplace_oauth_active_provider'

export type OAuthSessionData = {
  provider: OAuthProvider
  user: OAuthUser
}

type OAuthPendingPayload = {
  provider: OAuthProvider
  session: string
}

export function stringifyOAuthPending(payload: OAuthPendingPayload): string {
  return JSON.stringify(payload)
}

export function parseOAuthPending(raw: string): OAuthPendingPayload | null {
  try {
    const d = JSON.parse(raw) as OAuthPendingPayload
    if (d && isExtensionProvider(d.provider)) return d.session ? d : null
    if (!d || (d.provider !== 'gitcode' && d.provider !== 'github' && d.provider !== 'agentos') || !d.session) {
      return null
    }
    return d
  } catch {
    return null
  }
}

export function getOAuthStartUrl(provider: OAuthProvider): string {
  const base = (API_CONFIG.BASE_URL || '/api/v1').replace(/\/$/, '')
  return `${base}/auth/oauth/${encodeURIComponent(provider)}/start`
}

export async function exchangeOAuthSession(provider: OAuthProvider, sessionId: string): Promise<OAuthSessionData> {
  const base = (API_CONFIG.BASE_URL || '/api/v1').replace(/\/$/, '')
  const url = `${base}/auth/oauth/${encodeURIComponent(provider)}/session`
  const { data } = await axios.post<{ code: number; message: string; data: OAuthSessionData }>(
    url,
    { session: sessionId },
    {
      timeout: API_CONFIG.TIMEOUT,
      headers: API_CONFIG.HEADERS,
      // 后端在响应里 Set-Cookie（HttpOnly 会话），浏览器需接收同源 Cookie。
      withCredentials: true,
    },
  )
  if (data.code !== 200 || !data.data?.user) {
    throw new Error(data.message || 'OAuth session exchange failed')
  }
  if (data.data.provider !== provider) {
    throw new Error('OAuth provider mismatch')
  }
  return data.data
}

/** 依赖后端 HttpOnly 会话 Cookie 获取当前用户（不再传 Bearer）。 */
export async function fetchOAuthMe(): Promise<OAuthUser> {
  const base = (API_CONFIG.BASE_URL || '/api/v1').replace(/\/$/, '')
  const url = `${base}/auth/me`
  const { data } = await axios.get<{ code: number; message: string; data: OAuthUser }>(url, {
    headers: API_CONFIG.HEADERS,
    timeout: API_CONFIG.TIMEOUT,
    withCredentials: true,
  })
  if (data.code !== 200 || !data.data?.id) {
    throw new Error(data.message || 'auth/me failed')
  }
  // 服务端可配置 CSRF Cookie 名，前端据此读取，避免硬编码漂移。
  setCsrfCookieName(data.data.csrf_cookie_name)
  return data.data
}

/** 通知服务端删除会话（登出即失效），再清本地展示态。 */
export async function logoutOAuthSession(): Promise<void> {
  const base = (API_CONFIG.BASE_URL || '/api/v1').replace(/\/$/, '')
  const url = `${base}/auth/logout`
  // /auth/logout 是写请求，需带 CSRF 双提交 token；这里未走统一 client，需显式附加。
  const csrf = getCsrfToken()
  const headers = csrf
    ? { ...API_CONFIG.HEADERS, 'X-CSRF-Token': csrf }
    : API_CONFIG.HEADERS
  await axios.post(url, {}, {
    headers,
    timeout: API_CONFIG.TIMEOUT,
    withCredentials: true,
  })
}

/**
 * Resolve the profile for an identity_center SSO token (no vendor headers).
 * The backend `/auth/me` verifies the internal JWT and returns the same shape
 * as the vendor endpoint (id = sub, login = sub).
 */
export async function fetchIdentityCenterMe(accessToken: string): Promise<OAuthUser> {
  const base = (API_CONFIG.BASE_URL || '/api/v1').replace(/\/$/, '')
  const url = `${base}/auth/me`
  const { data } = await axios.get<{ code: number; message: string; data: OAuthUser }>(url, {
    headers: {
      ...API_CONFIG.HEADERS,
      Authorization: `Bearer ${accessToken}`,
    },
    timeout: API_CONFIG.TIMEOUT,
  })
  if (data.code !== 200 || !data.data?.id) {
    throw new Error(data.message || 'auth/me failed')
  }
  return data.data
}
