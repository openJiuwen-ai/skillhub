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
import {
  clearIdentityCenterCookie,
  resolveInitialIdentityToken,
  shouldClearIdentityCenterCookie,
} from './identityCenter'
import { fetchIdentityCenterMe, fetchOAuthMe, logoutOAuthSession } from '@/api/auth'

type GitCodeAuthState = {
  user: OAuthUser | null
  provider: OAuthProvider
  isAuthenticated: boolean
  /**
   * True while the identity_center SSO cookie is being validated against the
   * server (/auth/me in flight). Protected pages must wait for this to finish
   * before redirecting to /login; it never implies an authenticated user.
   */
  bootstrapping: boolean
  /** Skill 上架审核管理员（配置文件用户名，与 /auth/me 一致） */
  isMarketModerationAdmin: boolean
  login: (user: OAuthUser, provider: OAuthProvider) => void
  logout: () => void
}

const GitCodeAuthContext = createContext<GitCodeAuthState | null>(null)

export function GitCodeAuthProvider({ children }: { children: ReactNode }) {
  /**
   * First-frame session resolution: a valid identity_center SSO cookie wins over
   * the vendor session, so protected pages open without a login redirect and the
   * front-end identity matches the API-side identity (both fuser_*). Only when no
   * valid identity cookie exists do we fall back to the vendor session, whose real
   * credential lives in the backend HttpOnly session cookie and is validated via
   * /auth/me. The local display state (stored user) is read first so refreshing
   * /profile etc. never flashes an anonymous render and redirects to /login.
   */
  const { t } = useTranslation()
  const initialIdentityRef = useRef<string | null>(null)
  const initialIdentityResolvedRef = useRef(false)
  if (!initialIdentityResolvedRef.current) {
    // Resolve once per mount; without the flag a missing cookie (null) would
    // re-read document.cookie on every render.
    initialIdentityResolvedRef.current = true
    initialIdentityRef.current = resolveInitialIdentityToken()
  }
  const initialIdentityToken = initialIdentityRef.current

  // The first-frame user is only ever optimistic state previously validated by
  // the server (stored display state); the unverified identity JWT payload is
  // never used to claim an authenticated user. While an identity cookie is being
  // validated, bootstrapping keeps protected pages from redirecting to /login.
  const [bootstrapping, setBootstrapping] = useState(() => initialIdentityToken != null)
  const [user, setUser] = useState<OAuthUser | null>(() => getStoredOAuthUser())
  const [provider, setProvider] = useState<OAuthProvider>(() => getStoredOAuthProvider())
  /** 服务端登出失败时保留登录态并提示，可点「重试退出」。 */
  const [logoutError, setLogoutError] = useState(false)
  const logoutInFlightRef = useRef(false)

  /**
   * Avoid React.StrictMode (dev) double-mounting issuing /auth/me twice.
   * useRef survives StrictMode's mount → simulate unmount → mount, so the second
   * effect run skips via the guard; no abort is issued, the request finishes naturally.
   */
  const didRefreshRef = useRef(false)

  useEffect(() => {
    if (didRefreshRef.current) return
    didRefreshRef.current = true

    const p = getStoredOAuthProvider()
    setProvider(p)

    if (initialIdentityToken) {
      // The cookie token is already the session token (synchronous first frame);
      // /auth/me only fills the profile and validates the cookie.
      fetchIdentityCenterMe(initialIdentityToken)
        .then(profile => {
          setUser(profile)
          setBootstrapping(false)
        })
        .catch(err => {
          const status = (err as { response?: { status?: number } } | undefined)
            ?.response?.status
          if (!shouldClearIdentityCenterCookie(status)) {
            // Transient network error, timeout or upstream 5xx: keep the shared
            // SSO cookie; the profile simply stays empty until a later load retries.
            setBootstrapping(false)
            return
          }
          // Invalid/stale SSO cookie: drop it and fall back to the vendor session.
          clearIdentityCenterCookie()
          fetchOAuthMe()
            .then(profile => {
              const nextProvider = (profile.provider as OAuthProvider | undefined) || p
              setUser(profile)
              setProvider(nextProvider)
              setOAuthSession(profile, nextProvider)
              setBootstrapping(false)
            })
            .catch(err2 => {
              if (axios.isCancel(err2)) return
              const name = (err2 && (err2.name as string)) || ''
              if (name === 'CanceledError' || name === 'AbortError') return
              clearOAuthSession()
              setUser(null)
              setProvider('gitcode')
              setBootstrapping(false)
            })
        })
      return
    }

    setBootstrapping(false)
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
        // Vendor session is stale: clear it (no valid identity cookie existed on the
        // first frame, otherwise it would have been preferred).
        clearOAuthSession()
        setUser(null)
        setProvider('gitcode')
      })
  }, [])

  // The API layer silently drops the identity_center cookie on a mid-session 401
  // and retries with the vendor session; keep the UI in step by re-resolving the
  // vendor session (or clearing it) instead of still claiming the identity user.
  useEffect(() => {
    const onIdentitySessionExpired = () => {
      const storedProvider = getStoredOAuthProvider()
      fetchOAuthMe()
        .then(profile => {
          const nextProvider = (profile.provider as OAuthProvider | undefined) || storedProvider
          setUser(profile)
          setProvider(nextProvider)
          setOAuthSession(profile, nextProvider)
        })
        .catch(() => {
          clearOAuthSession()
          setUser(null)
          setProvider('gitcode')
        })
    }
    window.addEventListener('identity-session-expired', onIdentitySessionExpired)
    return () => window.removeEventListener('identity-session-expired', onIdentitySessionExpired)
  }, [])

  const login = useCallback((u: OAuthUser, p: OAuthProvider) => {
    setOAuthSession(u, p)
    setUser(u)
    setProvider(p)
  }, [])

  const logout = useCallback(() => {
    // 先清 identity_center SSO cookie（本地立即生效，避免下次加载自动恢复会话），
    // 再通知服务端删除会话（失败自动重试一次）；只有成功才清理本地登录态。
    if (logoutInFlightRef.current) return
    logoutInFlightRef.current = true
    clearIdentityCenterCookie()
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
      bootstrapping,
      isMarketModerationAdmin: Boolean(user?.is_market_moderation_admin),
      login,
      logout,
    }),
    [user, provider, bootstrapping, login, logout],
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
