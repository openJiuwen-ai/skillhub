// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import axios from 'axios'
import type { AxiosInstance, AxiosRequestConfig } from 'axios'
import { clearOAuthSession } from '@/auth/gitcodeStorage'
import {
  clearIdentityCenterCookie,
  getIdentityCenterToken,
  isIdentityTokenExpired,
} from '@/auth/identityCenter'
import { getAppAbsoluteUrl } from '@/utils/appBasePath'
import { API_CONFIG } from './config'

type RetryableRequestConfig = AxiosRequestConfig & {
  /** Whether this request used the identity_center SSO cookie as its bearer token. */
  __identityUsed?: boolean
  /** Whether the 401 retry already ran for this request (prevents loops). */
  __identityRetried?: boolean
}

let apiClient: AxiosInstance | null = null

// CSRF Cookie 名以服务端配置为准：GET /auth/me 返回 csrf_cookie_name 后覆盖。
// 保留默认值用于首次 /auth/me 之前的登录流程。
let csrfCookieName = 'skillhub_csrf'
const CSRF_HEADER_NAME = 'X-CSRF-Token'
const UNSAFE_METHODS = new Set(['post', 'put', 'patch', 'delete'])

/** 记录服务端下发的 CSRF Cookie 名（空值忽略）。 */
export function setCsrfCookieName(name?: string | null): void {
  const next = (name || '').trim()
  if (next) csrfCookieName = next
}

/** 从非 HttpOnly 的 CSRF Cookie 读取双提交 token（会话 token 本身在 HttpOnly Cookie 里）。 */
export function getCsrfToken(): string | null {
  if (typeof document === 'undefined') return null
  try {
    const pattern = new RegExp(`(?:^|;\\s*)${csrfCookieName}=([^;]+)`)
    const match = document.cookie.match(pattern)
    return match ? decodeURIComponent(match[1]) : null
  } catch {
    return null
  }
}

export function getApiClient(): AxiosInstance {
  if (!apiClient) {
    apiClient = axios.create({
      baseURL: API_CONFIG.BASE_URL,
      timeout: API_CONFIG.TIMEOUT,
      headers: API_CONFIG.HEADERS,
      // 浏览器通过同源 HttpOnly 会话 Cookie 鉴权。
      withCredentials: true,
    })

    // Request: a non-expired identity_center JWT cookie wins (browser SSO) and is
    // sent as Bearer; otherwise rely on the same-origin HttpOnly session cookie.
    // Unsafe methods additionally carry the CSRF double-submit token (R5).
    apiClient.interceptors.request.use(config => {
      const identityToken = getIdentityCenterToken()
      if (identityToken && !isIdentityTokenExpired(identityToken)) {
        config.headers.Authorization = `Bearer ${identityToken}`
        delete config.headers['X-OAuth-Provider']
        ;(config as RetryableRequestConfig).__identityUsed = true
      } else if ((config as RetryableRequestConfig).__identityUsed) {
        // Only undo a bearer this interceptor injected itself (the 401 retry path).
        // Never clobber Authorization / X-OAuth-Provider a caller set by hand.
        delete config.headers.Authorization
        delete config.headers['X-OAuth-Provider']
        ;(config as RetryableRequestConfig).__identityUsed = false
      }
      const method = (config.method || 'get').toLowerCase()
      if (UNSAFE_METHODS.has(method)) {
        const csrf = getCsrfToken()
        if (csrf) {
          config.headers[CSRF_HEADER_NAME] = csrf
        }
      }
      return config
    })

    // Response: on 401, drop the stale credential and recover instead of looping.
    apiClient.interceptors.response.use(
      response => response,
      error => {
        if (error.response?.status === 401) {
          const cfg = error.config as RetryableRequestConfig | undefined
          if (cfg?.__identityUsed && !cfg.__identityRetried) {
            // The identity_center JWT is stale or invalid: clear the SSO cookie
            // and retry once so a valid vendor session (if any) takes over.
            clearIdentityCenterCookie()
            // The auth context still claims the identity user; re-sync it with
            // the vendor session instead of leaving the UI out of step.
            window.dispatchEvent(new Event('identity-session-expired'))
            cfg.__identityRetried = true
            return getApiClient().request(cfg)
          }
          clearOAuthSession()
          clearIdentityCenterCookie()
          // Avoid redirect loops — only redirect if not already on login page
          if (!window.location.pathname.includes('/login')) {
            window.location.href = getAppAbsoluteUrl('/login')
          }
        }
        return Promise.reject(error)
      },
    )
  }
  return apiClient
}
