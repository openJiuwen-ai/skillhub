// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import { isExtensionProvider, type ExtensionProvider } from '@/identity_extensions/providers'

/**
 * 会话层改造后，浏览器不再保存任何 OAuth access_token：
 * - 会话由后端通过 HttpOnly Cookie 持有（JS 不可读）；
 * - 这里只保存展示用的用户信息与 provider，用于首帧渲染。
 */
const USER_KEY = 'marketplace_oauth_user'
const PROVIDER_KEY = 'marketplace_oauth_provider'
// 旧版本遗留键：登录/登出时顺手清理，避免残留第三方 token。
const LEGACY_TOKEN_KEY = 'marketplace_oauth_access_token'

export type OAuthProvider = 'gitcode' | 'github' | 'agentos' | ExtensionProvider

export type OAuthUser = {
  id: string
  name: string
  login: string
  avatar_url?: string | null
  /** GET /auth/me：是否在服务端配置的审核管理员列表中 */
  is_market_moderation_admin?: boolean
  /** GET /auth/me：会话所属 OAuth provider（用于新标签页恢复 GitHub 标星入口） */
  provider?: OAuthProvider
  /** GET /auth/me：服务端配置的 CSRF Cookie 名（前端不再硬编码） */
  csrf_cookie_name?: string
}

export type GitCodeUser = OAuthUser

export function getStoredOAuthUser(): OAuthUser | null {
  try {
    const raw = sessionStorage.getItem(USER_KEY)
    if (!raw) return null
    const u = JSON.parse(raw) as OAuthUser
    if (!u || typeof u.id !== 'string') return null
    return u
  } catch {
    return null
  }
}

export function getStoredOAuthProvider(): OAuthProvider {
  try {
    const p = (sessionStorage.getItem(PROVIDER_KEY) || '').trim().toLowerCase()
    if (p === 'github') return 'github'
    if (p === 'agentos') return 'agentos'
    if (isExtensionProvider(p)) return p
    return 'gitcode'
  } catch {
    return 'gitcode'
  }
}

export function setOAuthSession(user: OAuthUser, provider: OAuthProvider): void {
  try {
    // 清理旧版本可能残留的第三方 token。
    sessionStorage.removeItem(LEGACY_TOKEN_KEY)
  } catch {
    // ignore storage failures (private mode)
  }
  sessionStorage.setItem(USER_KEY, JSON.stringify(user))
  sessionStorage.setItem(PROVIDER_KEY, provider)
}

export function clearOAuthSession(): void {
  sessionStorage.removeItem(USER_KEY)
  sessionStorage.removeItem(PROVIDER_KEY)
  sessionStorage.removeItem(LEGACY_TOKEN_KEY)
}

// Backward-compatible aliases
export const getStoredGitCodeUser = getStoredOAuthUser
export const setGitCodeSession = (user: GitCodeUser, provider: OAuthProvider = 'gitcode'): void =>
  setOAuthSession(user, provider)
export const clearGitCodeSession = clearOAuthSession
