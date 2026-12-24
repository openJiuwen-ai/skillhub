import { defineStore } from 'pinia'
import { ref } from 'vue'
import OperationsAPI from '@/http/modules/operations.http.js'

export const useSiteConfigStore = defineStore('skillhub-site-config', () => {
  const config = ref(null)
  let pending
  let revision = 0

  /** 使用保存接口返回的最新公开配置，并忽略旧的在途查询。 */
  function setConfig(value) {
    revision += 1
    config.value = value
  }

  // 多个页面同时读取时共用一次公开配置请求。
  function load() {
    if (pending) return pending
    const current = revision
    pending = OperationsAPI.siteConfig({}, { silentError: true, timeout: 15000 }).then((value) => {
      if (!value || typeof value.gitcode_oauth_enabled !== 'boolean') throw new Error('站点配置接口响应不完整')
      if (current === revision) setConfig(value)
      return config.value
    }).finally(() => {
      pending = undefined
    })
    return pending
  }

  return { config, load, setConfig }
})
