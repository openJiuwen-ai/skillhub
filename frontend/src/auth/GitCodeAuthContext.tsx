// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

import {
  createContext,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ReactNode,
} from 'react'
import axios from 'axios'
import { Alert, Button, Snackbar } from '@mui/material'
import { useTranslation } from 'react-i18next'
import { logoutWithRetry } from './logoutFlow'
import {
  clearOAuthSession,
  getStoredOAuthProvider,
  getStoredOAuthUser,
  setOAuthSession,
  type OAuthProvider,
  type OAuthUser,
} from './gitcodeStorage'
import { fetchOAuthMe, logoutOAuthSession } from '@/api/auth'

type GitCodeAuthState = {
  user: OAuthUser | null
  provider: OAuthProvider
  isAuthenticated: boolean
  /** Skill 上架审核管理员（配置文件用户名，与 /auth/me 一致） */
  isMarketModerationAdmin: boolean
  login: (user: OAuthUser, provider: OAuthProvider) => void
  logout: () => void
}

const GitCodeAuthContext = createContext<GitCodeAuthState | null>(null)

export function GitCodeAuthProvider({ children }: { children: ReactNode }) {
  /**
   * 首帧即读本地展示态，避免刷新 /profile 等页时先渲染「未登录」、误跳 /login。
   * 真正的登录凭证由后端 HttpOnly 会话 Cookie 持有，启动后通过 /auth/me 校验。
   */
  const { t } = useTranslation()
  const [user, setUser] = useState<OAuthUser | null>(() => getStoredOAuthUser())
  const [provider, setProvider] = useState<OAuthProvider>(() => getStoredOAuthProvider())
  /** 服务端登出失败时保留登录态并提示，可点「重试退出」。 */
  const [logoutError, setLogoutError] = useState(false)
  const logoutInFlightRef = useRef(false)

  /**
   * 避免 React.StrictMode（dev）双挂载导致 /auth/me 请求两次。
   */
  const didRefreshRef = useRef(false)

  useEffect(() => {
    if (didRefreshRef.current) return
    didRefreshRef.current = true

    const p = getStoredOAuthProvider()
    setProvider(p)

    fetchOAuthMe()
      .then(profile => {
        const nextProvider = (profile.provider as OAuthProvider | undefined) || p
        setUser(profile)
        setProvider(nextProvider)
        setOAuthSession(profile, nextProvider)
      })
      .catch(err => {
        if (axios.isCancel(err)) return
        const name = (err && (err.name as string)) || ''
        if (name === 'CanceledError' || name === 'AbortError') return
        clearOAuthSession()
        setUser(null)
        setProvider('gitcode')
      })
  }, [])

  const login = useCallback((u: OAuthUser, p: OAuthProvider) => {
    setOAuthSession(u, p)
    setUser(u)
    setProvider(p)
  }, [])

  const logout = useCallback(() => {
    // 先通知服务端删除会话（失败自动重试一次）；只有成功才清理本地登录态。
    // 失败时保持登录态（服务端会话仍在），并提示用户重试退出。
    if (logoutInFlightRef.current) return
    logoutInFlightRef.current = true
    void (async () => {
      const result = await logoutWithRetry(logoutOAuthSession, { retries: 1 })
      logoutInFlightRef.current = false
      if (!result.ok) {
        console.error('server logout failed after retry', result.error)
        setLogoutError(true)
        return
      }
      clearOAuthSession()
      setUser(null)
      setProvider('gitcode')
      setLogoutError(false)
    })()
  }, [])

  const value = useMemo(
    () => ({
      user,
      provider,
      isAuthenticated: Boolean(user),
      isMarketModerationAdmin: Boolean(user?.is_market_moderation_admin),
      login,
      logout,
    }),
    [user, provider, login, logout],
  )

  return (
    <>
      <GitCodeAuthContext.Provider value={value}>{children}</GitCodeAuthContext.Provider>
      <Snackbar
        open={logoutError}
        onClose={() => setLogoutError(false)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'center' }}
      >
        <Alert
          severity="warning"
          onClose={() => setLogoutError(false)}
          action={
            <Button color="inherit" size="small" onClick={logout}>
              {t('appHeader.retryLogout')}
            </Button>
          }
        >
          {t('appHeader.serverLogoutFailed')}
        </Alert>
      </Snackbar>
    </>
  )
}

export function useGitCodeAuth(): GitCodeAuthState {
  const ctx = useContext(GitCodeAuthContext)
  if (!ctx) {
    throw new Error('useGitCodeAuth must be used within GitCodeAuthProvider')
  }
  return ctx
}
