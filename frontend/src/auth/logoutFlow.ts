// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

/**
 * 登出编排：先通知服务端删除会话（失败重试一次），只有成功才允许清理本地登录态。
 * 抽成纯函数便于单测「失败保持登录 / 重试成功清除」。
 */
export type LogoutAttemptResult = {
  ok: boolean
  attempts: number
  error?: unknown
}

export async function logoutWithRetry(
  serverLogout: () => Promise<void>,
  options: { retries?: number } = {},
): Promise<LogoutAttemptResult> {
  const retries = Math.max(0, Math.floor(options.retries ?? 1))
  let lastError: unknown
  for (let attempt = 1; attempt <= retries + 1; attempt += 1) {
    try {
      await serverLogout()
      return { ok: true, attempts: attempt }
    } catch (error) {
      lastError = error
    }
  }
  return { ok: false, attempts: retries + 1, error: lastError }
}
