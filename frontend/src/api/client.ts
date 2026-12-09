// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import axios from 'axios'
import type { AxiosInstance } from 'axios'
import { clearOAuthSession } from '@/auth/gitcodeStorage'
import { getAppAbsoluteUrl } from '@/utils/appBasePath'
import { API_CONFIG } from './config'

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

    // Request: 写请求附带 CSRF 双提交 token；不再注入第三方 Bearer。
    apiClient.interceptors.request.use(config => {
      const method = (config.method || 'get').toLowerCase()
      if (UNSAFE_METHODS.has(method)) {
        const csrf = getCsrfToken()
        if (csrf) {
          config.headers[CSRF_HEADER_NAME] = csrf
        }
      }
      return config
    })

    // Response: on 401, clear local state and redirect to login
    apiClient.interceptors.response.use(
      response => response,
      error => {
        if (error.response?.status === 401) {
          clearOAuthSession()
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
