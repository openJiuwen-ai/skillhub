const CALLBACK_PARAMS = ['oauth_provider', 'oauth_session', 'oauth_error', 'oauth_status', 'oauth_error_code']
const PENDING_KEY = 'skillhub:oauth-pending'
let oauthCallback = null

// 在创建 hash 路由前接收后端 /login 回跳并清除地址栏的一次性会话。
export function captureOAuthCallback() {
  const url = new URL(window.location.href)
  const login = new URL(import.meta.env.BASE_URL, url.origin)
  const loginPath = login.pathname.replace(/\/$/, '') + '/login'
  const hasLoginHash = url.hash.split('?')[0] === '#/login'
  if (url.pathname !== loginPath && !hasLoginHash) return
  if (!CALLBACK_PARAMS.some((key) => url.searchParams.has(key))) return

  const [provider, session, error, status, errorCode] = CALLBACK_PARAMS.map((key) => {
    const values = url.searchParams.getAll(key)
    return values.length === 1 ? values[0] : ''
  })
  oauthCallback = { provider, session, error, status, errorCode }
  login.hash = '/login'
  window.history.replaceState(window.history.state, '', login)
}

export function takeOAuthCallback() {
  const callback = oauthCallback
  oauthCallback = null
  return callback
}

/**
 * 在用户点击时同步打开授权窗口，并为这一次授权建立独立的同源通道。
 * 通道 ID 只保存在授权窗口的同源会话存储中。
 */
export function openOAuthWindow(url, onCallback) {
  const popup = window.open('about:blank', '_blank', 'popup,width=580,height=760')
  if (!popup) throw new Error('授权窗口被浏览器拦截，请允许弹窗后重试。')

  let channel
  try {
    const id = Array.from(crypto.getRandomValues(new Uint8Array(16)), (value) => value.toString(16).padStart(2, '0')).join('')
    const channelName = 'skillhub:oauth:' + id
    channel = new BroadcastChannel(channelName)
    channel.onmessage = ({ origin, data }) => {
      if (origin === window.location.origin && data) onCallback(data)
    }
    popup.sessionStorage.setItem(PENDING_KEY, JSON.stringify({ channelName }))
    popup.opener = null
    popup.location.replace(url)
  } catch (error) {
    channel?.close()
    popup.close()
    throw error
  }

  return {
    get closed() { return popup.closed },
    getStartError() {
      try {
        // 代理与前端同源时，可以在原页面显示授权入口的直接失败响应。
        if (popup.location.href !== url || popup.document.readyState !== 'complete' || popup.document.contentType !== 'application/json') return ''
        const body = JSON.parse(popup.document.body.textContent)
        return body?.message || '暂时无法发起授权，请重试。'
      } catch {
        return ''
      }
    },
    close() {
      channel.close()
      if (!popup.closed) popup.close()
    }
  }
}

/** 将后端回跳的一次性会话或错误交给发起授权的窗口。 */
export function sendOAuthCallback(channelName, callback) {
  if (!/^skillhub:oauth:[0-9a-f]{32}$/.test(channelName)) throw new Error('授权窗口信息无效，请重新登录。')
  const channel = new BroadcastChannel(channelName)
  try {
    channel.postMessage(callback)
  } finally {
    channel.close()
  }
}

export function takePendingOAuth() {
  const data = sessionStorage.getItem(PENDING_KEY)
  sessionStorage.removeItem(PENDING_KEY)
  return data ? JSON.parse(data) : null
}

/** 只接受 Vue Router 中可访问的站内返回地址。 */
export function resolveReturnPath(router, path) {
  const fallback = router.resolve({ name: 'dashboard' }).fullPath
  if (typeof path !== 'string' || !path.startsWith('/') || path.startsWith('//') || path.includes('\\')) return fallback
  const target = router.resolve(path)
  return target.name && !['login', 'auth-unavailable', 'not-found'].includes(target.name) ? target.fullPath : fallback
}
