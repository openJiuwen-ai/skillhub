export function getEnvConfig(env) {
  const host = env.VITE_APP_API_URL?.trim()
  const apiPrefix = env.VITE_APP_API_BASE?.trim().replace(/^\/+|\/+$/g, '')
  const apiBase = apiPrefix ? `/${apiPrefix}` : ''
  const proxyPort = env.VITE_APP_PROXY_PORT?.trim()
  const apiTarget = host ? new URL(host) : null

  if (apiTarget && proxyPort) {
    apiTarget.port = proxyPort
  }

  const isProxyEnabled = (env.VITE_APP_PROXY_ENABLE || 'true').toLowerCase() === 'true'
  const apiBaseURL = isProxyEnabled || !apiTarget ? apiBase : apiTarget.origin + apiBase

  return {
    base: env.VITE_APP_BASE || '/',
    apiBase,
    apiTarget: apiTarget?.origin || '',
    isProxyEnabled,
    apiBaseURL,
    port: Number(env.VITE_APP_PORT) || 3000
  }
}
