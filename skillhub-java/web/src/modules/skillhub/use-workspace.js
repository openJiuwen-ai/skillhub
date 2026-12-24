import { computed, ref, watch } from 'vue'
import { message, Modal } from 'ant-design-vue'
import { useRoute, useRouter } from 'vue-router'
import { formatSkillHubTime } from '@/utils/skillhub-time.js'

export const parentBreadcrumbKey = Symbol('parentBreadcrumb')

export function useQuery(fetcher, initial = null) {
  const data = ref(initial)
  const isLoading = ref(false)
  const error = ref(null)
  let requestId = 0

  async function load() {
    const id = ++requestId
    isLoading.value = true
    error.value = null
    try {
      const result = await fetcher()
      if (id === requestId) data.value = result ?? initial
      return result
    } catch (failure) {
      if (id === requestId) error.value = failure
      return undefined
    } finally {
      if (id === requestId) isLoading.value = false
    }
  }

  return { data, isLoading, error, load }
}

export function useAction() {
  const isSaving = ref(false)

  async function run(task, success) {
    if (isSaving.value) return undefined
    isSaving.value = true
    try {
      const result = await task()
      if (success) message.success(success)
      return result
    } catch {
      return undefined
    } finally {
      isSaving.value = false
    }
  }

  return { isSaving, run }
}

/** 根据发布入口定位个人中心、草稿列表或正在更新的资产。 */
export function publishParentLocation({ mode, asset }) {
  if (typeof asset === 'string' && asset) {
    if (mode === 'draft') return { name: 'profile', query: { tab: 'drafts' } }
    return { name: 'asset-manage', params: { id: asset } }
  }
  return { name: 'profile' }
}

export function useListState(defaults) {
  const route = useRoute()
  const router = useRouter()
  const filters = computed(() => Object.fromEntries(Object.entries(defaults).map(([key, initial]) => {
    const value = route.query[key]
    if (typeof value !== 'string') return [key, initial]
    return [key, typeof initial === 'number' ? Math.max(1, Math.trunc(Number(value) || initial)) : value]
  })))
  const keyword = ref(filters.value.keyword || '')
  watch(() => filters.value.keyword, (value) => { keyword.value = value || '' })

  function update(patch) {
    const query = { ...route.query }
    for (const [key, value] of Object.entries({ ...filters.value, ...patch })) {
      if (value === defaults[key] || value === '' || value == null) delete query[key]
      else query[key] = String(value)
    }
    return router.replace({ query })
  }

  function search(patch = {}) {
    return update({ ...patch, pageNum: 1 })
  }

  return { route, filters, keyword, update, search }
}

export function useSequenceEditor({ saveRecord, fetchRows, reload, isEditable = () => true }) {
  const editing = ref(null)
  const { isSaving, run } = useAction()

  function edit(record) {
    editing.value = record ? { ...record } : {}
  }

  async function save(values, next = false) {
    await run(async () => {
      const current = editing.value
      const rows = next ? await fetchRows() : []
      const index = rows.findIndex(({ id }) => id === current.id)
      const candidates = index < 0 ? [] : rows.slice(index + 1)
      await saveRecord({ ...values, id: current.id })
      message.success('已保存')
      if (!next) {
        editing.value = null
      } else {
        let latest
        try {
          latest = await fetchRows()
        } catch {
          editing.value = null
          await reload()
          return
        }
        const survivor = candidates.map(({ id }) => latest.find((item) => item.id === id)).find((item) => item && isEditable(item))
        editing.value = survivor ? { ...survivor } : null
        if (!survivor) message.info('已处理到当前列表末尾')
      }
      await reload()
    })
  }

  return { editing, edit, save, isSaving }
}

export async function readPage(fetcher, params, options) {
  const result = await fetcher(params, options)
  const lastPage = Math.max(1, result?.pages || 1)
  return result?.pageNum > lastPage ? fetcher({ ...params, pageNum: lastPage }, options) : result
}

export async function readSequence(fetcher, params, options) {
  const first = await fetcher({ ...params, pageNum: 1, pageSize: 100 }, options)
  const rows = first?.records || []
  if (first?.pages > 1) {
    const requests = Array.from({ length: first.pages - 1 }, (_, index) => fetcher({ ...params, pageNum: index + 2, pageSize: 100 }, options))
    for (const result of await Promise.all(requests)) rows.push(...(result?.records || []))
  }
  return rows
}

export function confirmAction(title, content, onOk) {
  Modal.confirm({ title, content, okText: '确认', cancelText: '取消', okButtonProps: { danger: true }, onOk })
}

export function confirmDiscard() {
  return new Promise((resolve) => {
    Modal.confirm({
      title: '放弃未保存的修改？', content: '当前输入将在关闭后清除。', okText: '放弃修改', cancelText: '继续编辑',
      onOk: () => resolve(true), onCancel: () => resolve(false)
    })
  })
}

export function formatDate(value, short = false) {
  if (!value) return '—'
  const time = typeof value === 'number' ? formatSkillHubTime(value) : value
  return short ? time.slice(5, 10) : time
}

export function downloadFile({ blob, name }) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}

export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text)
    message.success('已复制')
  } catch {
    message.info('请选中文本后手动复制')
  }
}
