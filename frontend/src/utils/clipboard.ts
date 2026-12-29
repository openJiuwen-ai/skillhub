// Copyright (c) Huawei Technologies Co., Ltd. 2026. All rights reserved.

// 在普通 HTTP 部署或剪贴板权限受限时，通过浏览器的选区复制。结束后将焦点还给触发按钮。
function copySelection(text: string): boolean {
  const trigger = document.activeElement
  const field = document.createElement('textarea')
  field.readOnly = true
  field.tabIndex = -1
  field.value = text
  field.style.cssText = 'position:fixed;inset:0 auto auto 0;opacity:0;pointer-events:none'
  document.body.append(field)
  try {
    field.focus({ preventScroll: true })
    field.select()
    return document.execCommand('copy')
  } finally {
    field.remove()
    if (trigger instanceof HTMLElement && trigger.isConnected) trigger.focus({ preventScroll: true })
  }
}

export async function copyTextToClipboard(text: string): Promise<boolean> {
  if (typeof document === 'undefined') return false
  try {
    if (window.isSecureContext && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // 浏览器也可能在调用时拒绝写入，继续尝试选区复制。
  }
  try {
    return copySelection(text)
  } catch {
    return false
  }
}
