// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

/**
 * Copy text to clipboard with a fallback for non-secure contexts.
 * `navigator.clipboard` requires HTTPS or localhost (Secure Context). When the
 * page is served over plain http on a custom host (e.g. http://skillhub.local),
 * `navigator.clipboard` is undefined and `writeText` throws; fall back to the
 * legacy `document.execCommand('copy')` approach via a hidden textarea.
 */
export async function copyTextToClipboard(value: string): Promise<boolean> {
  // Prefer the async Clipboard API when available in a secure context.
  if (typeof window !== 'undefined' && window.isSecureContext && navigator?.clipboard?.writeText) {
    try {
      await navigator.clipboard.writeText(value)
      return true
    } catch {
      // fall through to legacy path
    }
  }
  // Legacy fallback: hidden textarea + execCommand('copy').
  if (typeof document === 'undefined') return false
  const ta = document.createElement('textarea')
  ta.value = value
  ta.setAttribute('readonly', '')
  ta.style.position = 'fixed'
  ta.style.top = '0'
  ta.style.left = '0'
  ta.style.width = '1px'
  ta.style.height = '1px'
  ta.style.padding = '0'
  ta.style.border = 'none'
  ta.style.outline = 'none'
  ta.style.boxShadow = 'none'
  ta.style.background = 'transparent'
  document.body.appendChild(ta)
  try {
    ta.focus()
    ta.select()
    ta.setSelectionRange(0, value.length)
    const ok = document.execCommand('copy')
    return ok
  } catch {
    return false
  } finally {
    document.body.removeChild(ta)
  }
}
