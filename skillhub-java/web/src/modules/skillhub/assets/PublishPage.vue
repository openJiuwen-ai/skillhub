<template>
  <section>
    <PageHeader :title="title" :description="description" show-back :back-to="backPath" :back-label="backLabel" />

    <a-card title="发布方式" class="m-b-md" :body-style="{ padding: '16px 20px' }">
      <a-radio-group :value="mode" class="release-modes" aria-label="发布方式" :disabled="isSaving"
        @change="handleModeChange($event.target.value)">
        <a-radio value="new" class="release-choice" :class="{ 'is-selected': mode === 'new' }">
          <span class="release-choice-label">
            <span class="release-choice-icon" aria-hidden="true"><PlusOutlined /></span>
            <span>
              <strong>首次发布</strong>
              <small>创建资产并提交首个版本</small>
            </span>
          </span>
        </a-radio>
        <a-radio value="draft" class="release-choice" :class="{ 'is-selected': isDraftMode }">
          <span class="release-choice-label">
            <span class="release-choice-icon" aria-hidden="true"><EditOutlined /></span>
            <span><strong>发布草稿</strong><small>从已保存的版本提交审核</small></span>
          </span>
        </a-radio>
        <a-radio value="update" class="release-choice" :class="{ 'is-selected': mode === 'update' }">
          <span class="release-choice-label">
            <span class="release-choice-icon" aria-hidden="true"><BranchesOutlined /></span>
            <span>
              <strong>更新已有资产</strong>
              <small>上传新版本并提交审核</small>
            </span>
          </span>
        </a-radio>
      </a-radio-group>

      <div v-if="isDraftMode" class="release-target">
        <a-form layout="vertical">
          <a-form-item label="我的草稿" class="!mb-0">
            <a-select :value="selectedDraft?.value" :options="draftChoices" :loading="isLoadingDrafts"
              :disabled="isSaving" show-search allow-clear option-filter-prop="label" placeholder="搜索草稿名称或版本"
              @change="handleDraftChange">
              <template #notFoundContent>{{ isLoadingDrafts ? '正在加载草稿' : '没有可选草稿' }}</template>
            </a-select>
          </a-form-item>
        </a-form>
        <a-alert v-if="draftsError" type="error" show-icon class="m-t-sm" :message="draftsError.message || '草稿列表加载失败'">
          <template #action><a-button size="small" @click="loadDrafts">重试</a-button></template>
        </a-alert>
        <a-alert v-else-if="assetId && !selectedDraft && !isLoadingDrafts" type="warning" show-icon class="m-t-sm"
          message="原草稿已不在待发布列表中，请重新选择。" />
      </div>

      <div v-if="isUpdate" class="release-target">
        <a-form layout="vertical" :disabled="isSaving" class="target-fields">
          <a-form-item label="我的公开资产" class="!mb-0">
            <a-select :value="assetId || undefined" :options="assetOptions" :loading="isFindingAssets"
              show-search allow-clear :filter-option="false" placeholder="搜索资产名称或标识"
              @search="assetKeyword = $event" @change="handleAssetChange($event || '')">
              <template #notFoundContent>{{ isFindingAssets ? '正在查找资产' : '没有匹配的公开资产' }}</template>
            </a-select>
          </a-form-item>
          <a-form-item label="按资产 ID 定位" class="!mb-0">
            <a-input-search v-model:value="assetIdInput" :maxlength="50" placeholder="输入已发布资产的 ID"
              enter-button="查找" @search="handleAssetIdSearch" />
          </a-form-item>
        </a-form>

        <a-alert v-if="assetOptionsError" type="warning" show-icon message="资产候选列表加载失败" class="m-t-sm">
          <template #action><a-button size="small" @click="loadAssetOptions">重试</a-button></template>
        </a-alert>
        <a-skeleton v-if="assetId && isLoadingTarget" class="m-t-md" active avatar :paragraph="{ rows: 1 }" />
        <a-alert v-else-if="assetId && targetError" type="error" show-icon class="m-t-sm"
          :message="targetError.message || '资产加载失败'">
          <template #action><a-button size="small" @click="loadTarget">重试</a-button></template>
        </a-alert>
        <a-alert v-else-if="target && targetIssue" type="warning" show-icon class="m-t-sm" :message="targetIssue" />
        <a-flex v-else-if="target" class="target-summary" justify="space-between" align="center" wrap="wrap" gap="middle">
          <a-flex align="center" gap="middle">
            <AssetIcon :type="target.assetType" class="target-icon" />
            <div>
              <a-flex align="center" wrap="wrap" gap="small">
                <strong>{{ target.displayName || target.name }}</strong>
                <StatusTag :value="target.lifecycle" class="!mr-0" />
              </a-flex>
              <span class="text-prompt">{{ target.name }} · {{ optionLabel(assetTypes, target.assetType) }} · ID {{ target.assetId }}</span>
            </div>
          </a-flex>
          <div class="target-version text-prompt">
            <span v-if="highestVersion">已有最高版本 <strong>{{ highestVersion }}</strong></span>
            <span v-else-if="targetInfo?.displayVersion?.version">当前版本 <strong>{{ targetInfo.displayVersion.version }}</strong></span>
            <span v-if="suggestedVersion" class="version-suggestion">建议包内版本 {{ suggestedVersion }}</span>
          </div>
        </a-flex>
      </div>
    </a-card>

    <div class="release-layout" :class="{ 'single-column': isDraftMode && !canChooseFlow }">
      <a-card v-if="isDraftMode" title="草稿信息" :body-style="{ padding: '16px 20px' }">
        <a-skeleton v-if="isLoadingDrafts" active :paragraph="{ rows: 2 }" />
        <template v-else-if="selectedDraft">
          <a-flex align="center" gap="small" class="m-b-md">
            <AssetIcon :type="selectedDraft.assetType" class="target-icon" />
            <strong>{{ selectedDraft.displayName || selectedDraft.name }}</strong>
            <StatusTag value="draft" />
          </a-flex>
          <a-descriptions size="small" bordered :column="2">
            <a-descriptions-item label="资产标识">{{ selectedDraft.name }}</a-descriptions-item>
            <a-descriptions-item label="草稿版本">{{ selectedDraft.version || '—' }}</a-descriptions-item>
            <a-descriptions-item label="类型">{{ optionLabel(assetTypes, selectedDraft.assetType) }}</a-descriptions-item>
            <a-descriptions-item label="分类">{{ selectedDraft.categoryName || '未分类' }}</a-descriptions-item>
            <a-descriptions-item label="标签" :span="2">
              <a-tag v-for="tag in selectedDraft.tags || []" :key="tag">{{ tag }}</a-tag>
              <span v-if="!selectedDraft.tags?.length">—</span>
            </a-descriptions-item>
          </a-descriptions>
        </template>
        <a-empty v-else description="请选择草稿" />
      </a-card>
      <div v-else class="release-package">
        <a-card title="发布包" :body-style="{ padding: '16px 20px' }">
          <a-upload-dragger accept=".zip" :multiple="false" :before-upload="handleZip" :show-upload-list="false"
            :disabled="!canImport || isSaving || isInspecting" :class="{ 'has-package': metadata }">
            <span class="drop-symbol" aria-hidden="true"><InboxOutlined /></span>
            <p class="drop-title">{{ isPacking ? '正在打包目录' : isInspecting ? '正在校验资产包' : metadata ? '点击或拖入 ZIP 替换资产包' : '点击或拖入 ZIP 资产包' }}</p>
            <p class="drop-note">{{ canImport ? '从 ZIP 内读取名称、标识、类型和版本' : '先选择一个已发布的资产' }}</p>
          </a-upload-dragger>
          <a-flex align="center" justify="space-between" wrap="wrap" gap="small" class="m-t-sm">
            <span class="text-prompt text-sm break-all">{{ inspectingName || '选择包含 plugin.yaml 的目录，自动打包为 ZIP。' }}</span>
            <a-button :disabled="!canImport || isSaving || isInspecting" @click="directoryInput?.click()">
              <FolderOpenOutlined />{{ metadata ? '更换目录' : '选择目录' }}
            </a-button>
            <input ref="directoryInput" type="file" webkitdirectory multiple hidden @change="handleDirectory">
          </a-flex>
          <a-skeleton v-if="isInspecting" class="m-t-md" active :title="false" :paragraph="{ rows: 2 }" />
          <a-alert v-if="packageError" type="error" show-icon :message="packageError" class="m-t-md" />

          <div v-if="metadata" class="package-result">
            <a-flex align="center" gap="small" wrap="wrap" class="m-b-md">
              <FileZipOutlined class="text-brand" />
              <strong class="break-all">{{ packageFile.name }}</strong>
              <a-tag color="green" class="!mr-0">校验通过</a-tag>
              <span class="text-prompt">{{ metadata.files?.length || 0 }} 个文件 · {{ fileSize(metadata.fileSize) }}</span>
              <a-button type="text" size="small" class="ml-auto" :disabled="isSaving" @click="clearPackage">移除</a-button>
            </a-flex>
            <a-descriptions size="small" bordered :column="2">
              <a-descriptions-item label="显示名称">{{ metadata.displayName || metadata.name }}</a-descriptions-item>
              <a-descriptions-item label="资产标识">{{ metadata.name }}</a-descriptions-item>
              <a-descriptions-item label="资产类型">{{ optionLabel(assetTypes, metadata.assetType) }}</a-descriptions-item>
              <a-descriptions-item label="包内版本">{{ metadata.version }}</a-descriptions-item>
              <a-descriptions-item v-if="metadata.tags?.length" label="标签" :span="2">{{ metadata.tags.join('、') }}</a-descriptions-item>
              <a-descriptions-item v-if="metadata.description" label="说明" :span="2">{{ metadata.description }}</a-descriptions-item>
            </a-descriptions>
            <a-alert v-if="duplicateVersion" type="error" show-icon class="m-t-md"
              :message="'版本 ' + metadata.version + ' 已存在，请修改包内版本后重新导入。'" />
            <a-alert v-for="(warning, index) in metadata.warnings || []" :key="index" type="warning" show-icon
              class="m-t-sm" :message="warning.file ? warning.file + ' · ' + warning.message : warning.message" />
            <AssetFileExplorer v-if="metadata.files?.length" :files="metadata.files" :archive="packageFile" class="m-t-md" />
          </div>
        </a-card>
      </div>

      <aside v-if="!isDraftMode || canChooseFlow">
        <a-card title="发布设置" :body-style="{ padding: '16px 20px' }">
          <a-form layout="vertical" :disabled="isSaving">
            <template v-if="mode === 'new'">
              <a-form-item label="可见范围" :extra="visibilityHint">
                <a-radio-group v-model:value="visibility" :options="visibilityOptions" />
              </a-form-item>
              <a-form-item label="分类">
                <a-select v-model:value="categoryId" :options="categories" :loading="isLoadingCategories"
                  show-search option-filter-prop="label" allow-clear placeholder="选择已有分类（可选）" />
              </a-form-item>
            </template>
            <template v-else-if="isUpdate">
              <a-descriptions size="small" :column="2" bordered>
                <a-descriptions-item label="可见范围">
                  <StatusTag v-if="target" :value="target.visibility" />
                  <span v-else>—</span>
                </a-descriptions-item>
                <a-descriptions-item label="分类">{{ target ? target.categoryName || '未分类' : '—' }}</a-descriptions-item>
              </a-descriptions>
              <p class="text-prompt text-sm m-t-xs m-b-md">新版本沿用原资产的可见范围和分类。</p>
            </template>
            <a-form-item v-if="canSaveDraft" label="自定义标签" :validate-status="tagError ? 'error' : undefined"
              :help="tagError || undefined" extra="按回车添加。和包内标签合并后，保存草稿需要 1 至 20 个标签。">
              <a-select mode="tags" :value="customTags" :options="[]" :token-separators="[',', '，']"
                placeholder="输入标签（可选）" @change="handleTagsChange" />
            </a-form-item>
            <a-form-item v-if="canChooseFlow" label="外部审核流程" extra="留空时仅执行内置扫描。">
              <a-select v-model:value="flowId" :options="flowOptions" :loading="isLoadingFlows" allow-clear show-search
                option-filter-prop="label" placeholder="选择启用的流程（可选）" />
            </a-form-item>
            <a-form-item v-if="!isDraftMode" label="版本说明" class="!mb-0">
              <a-textarea v-model:value="notes" :auto-size="{ minRows: 3, maxRows: 7 }" :maxlength="10000"
                show-count placeholder="说明本次新增内容、修复和使用影响" />
            </a-form-item>
          </a-form>
        </a-card>
      </aside>
    </div>

    <a-alert v-if="submitError" :message="submitError" type="error" show-icon class="m-t-md" />
    <a-flex class="release-footer" align="center" justify="space-between" wrap="wrap" :gap="10">
      <div class="min-w-0">
        <strong class="block">{{ submissionTitle }}</strong>
        <p v-if="submissionHint" class="m-0 text-sm text-prompt">{{ submissionHint }}</p>
      </div>
      <a-flex align="center" justify="flex-end" wrap="wrap" gap="small" class="ml-auto">
        <a-button type="text" :disabled="isSaving" @click="router.push(backPath)">取消</a-button>
        <a-button v-if="canSaveDraft" :loading="isSaving && saveMode === 'draft'"
          :disabled="!canSubmit || Boolean(tagError)" @click="handleSave(true)">保存草稿</a-button>
        <a-button type="primary" :loading="isSaving && saveMode === 'publish'"
          :disabled="!canSubmit" @click="handleSave(false)">{{ isDraftMode ? '提交草稿审核' : '提交审核' }}</a-button>
      </a-flex>
    </a-flex>
  </section>
</template>

<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router'
import { message } from 'ant-design-vue'
import { BranchesOutlined, EditOutlined, FileZipOutlined, FolderOpenOutlined, InboxOutlined, PlusOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { zipAssetDirectory } from '@/utils/asset-archive.js'
import { assetTypes, optionLabel, visibilityOptions } from '../constants.js'
import { confirmDiscard, publishParentLocation, readSequence, useQuery } from '../use-workspace.js'
import { assetCategories, fileSize } from './asset-data.js'
import AssetIcon from './AssetIcon.vue'
import AssetFileExplorer from './AssetFileExplorer.vue'
import PageHeader from '../components/PageHeader.vue'
import StatusTag from '../components/StatusTag.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const assetId = computed(() => typeof route.query.asset === 'string' ? route.query.asset : '')
const draftVersionId = computed(() => typeof route.query.version === 'string' ? route.query.version : '')
const isDraftMode = computed(() => route.query.mode === 'draft')
const isUpdate = computed(() => !isDraftMode.value && (Boolean(assetId.value) || route.query.mode === 'update'))
const mode = computed(() => isDraftMode.value ? 'draft' : isUpdate.value ? 'update' : 'new')
const draftsLink = { name: 'profile', query: { tab: 'drafts' } }
const backPath = publishParentLocation(route.query)
const backLabel = backPath.name === 'asset-manage' ? '返回资产管理' :
  backPath.query?.tab === 'drafts' ? '返回我的草稿' : '返回个人中心'
const options = { silentError: true }

const visibility = ref('public')
const categoryId = ref(undefined)
const flowId = ref(undefined)
const notes = ref('')
const customTags = ref([])
const assetKeyword = ref('')
const assetIdInput = ref('')
const packageFile = shallowRef(null)
const metadata = ref(null)
const inspectingName = ref('')
const packageError = ref('')
const submitError = ref('')
const isInspecting = ref(false)
const isPacking = ref(false)
const directoryInput = ref(null)
const isSaving = ref(false)
const saveMode = ref('')
let packageRequest = 0
const isSubmitted = ref(false)

const { data: targetInfo, error: targetError, isLoading: isLoadingTarget, load: loadTarget } = useQuery(() =>
  isUpdate.value && assetId.value ? http.AssetAPI.detail({ id: assetId.value }, options) : null
)
const target = computed(() => targetInfo.value?.asset?.assetId === assetId.value ? targetInfo.value.asset : null)
const title = computed(() => ({ new: '发布资产', draft: '发布草稿', update: '发布新版本' })[mode.value])
const description = computed(() => ({
  new: '上传 ZIP 或选择技能目录，校验后可保存草稿或提交审核。',
  draft: '选择已保存的草稿，确认版本后提交审核。',
  update: '选择已发布的资产，导入新版本资产包并提交审核。'
})[mode.value])
const targetIssue = computed(() => {
  if (!target.value) return ''
  if (!auth.user?.id || target.value.publisherId !== auth.user.id) return '请选择自己发布的资产。'
  if (target.value.lifecycle === 'draft') return '请切换到「发布草稿」，选择要送审的版本。'
  if (target.value.lifecycle !== 'published') return '请选择已发布的资产更新版本。'
  return ''
})
const canImport = computed(() => !isDraftMode.value && (!isUpdate.value || Boolean(target.value && !targetIssue.value && !isLoadingTarget.value && !targetError.value)))
const canSaveDraft = computed(() => mode.value === 'new')
const canChooseFlow = computed(() => Boolean(auth.user?.permissions?.includes('review_flow.manage')))

const { data: draftChoices, error: draftsError, isLoading: isLoadingDrafts, load: loadDrafts } = useQuery(async () => {
  const ownerId = auth.user?.id
  if (!isDraftMode.value || !ownerId) return []
  const rows = await readSequence(http.AssetAPI.list, { lifecycle: 'draft' }, options)
  return rows.filter(({ assetId, versionId, publisherId, lifecycle, moderationStatus }) =>
    assetId && versionId && publisherId === ownerId && lifecycle === 'draft' && moderationStatus === 'DRAFT')
    .map((draft) => ({
      ...draft, value: draft.versionId,
      label: [draft.displayName || draft.name, draft.version && ('v' + draft.version)].filter(Boolean).join(' · ')
    }))
}, [])
const selectedDraft = computed(() => {
  const matches = draftChoices.value.filter((draft) => draft.assetId === assetId.value &&
    (!draftVersionId.value || draft.versionId === draftVersionId.value))
  return matches.length === 1 ? matches[0] : null
})

const { data: categories, isLoading: isLoadingCategories, load: loadCategories } = useQuery(async () => {
  const page = await http.AssetAPI.list({ pageNum: 1, pageSize: 100 }, options)
  return assetCategories(page?.records || [])
}, [])
const { data: flowOptions, isLoading: isLoadingFlows, load: loadFlows } = useQuery(async () => {
  const flows = await readSequence(http.ReviewAPI.flows, { enabled: true }, options)
  return flows.map(({ flowId, flowName }) => ({ value: flowId, label: flowName }))
}, [])
const { data: ownedAssets, error: assetOptionsError, isLoading: isFindingAssets, load: loadAssetOptions } = useQuery(async () => {
  const ownerId = auth.user?.id
  const keyword = assetKeyword.value.trim()
  if (!ownerId) return []
  const rows = await readSequence(http.AssetAPI.list, { keyword: keyword || undefined }, options)
  return rows.filter(({ publisherId }) => publisherId === ownerId)
}, [])
const assetOptions = computed(() => {
  const items = ownedAssets.value.map(({ assetId, displayName, name }) => ({
    value: assetId, label: displayName && displayName !== name ? displayName + ' · ' + name : name
  }))
  if (assetId.value && !items.some(({ value }) => value === assetId.value)) {
    items.unshift({ value: assetId.value, label: target.value?.displayName || target.value?.name || assetId.value })
  }
  return items
})
const { data: versions, load: loadVersions } = useQuery(
  () => canImport.value && assetId.value ? readSequence(http.AssetAPI.versions, { id: assetId.value }, options) : [],
  []
)
const versionOrder = new Intl.Collator('en', { numeric: true })
const highestVersion = computed(() => versions.value.reduce((highest, { version }) =>
  version && (!highest || versionOrder.compare(version, highest) > 0) ? version : highest, ''))
const suggestedVersion = computed(() => {
  const match = highestVersion.value.match(/^(\d+\.\d+\.)(\d+)$/)
  return match ? match[1] + String(BigInt(match[2]) + 1n) : ''
})
const duplicateVersion = computed(() => {
  if (!target.value || !metadata.value) return false
  const version = metadata.value.version
  return targetInfo.value.displayVersion?.version === version || versions.value.some((entry) => entry.version === version)
})
const draftTags = computed(() => [...new Set([...(metadata.value?.tags || []), ...customTags.value])])
const tagError = computed(() => {
  if (metadata.value && !draftTags.value.length) return '请添加至少一个标签后保存草稿。'
  if (draftTags.value.length > 20) return '包内标签与自定义标签合计最多 20 个。'
  if (draftTags.value.some((tag) => tag.length > 64 || /[,，\x00-\x1f\x7f]/.test(tag))) return '标签最多 64 个字符，请移除逗号或控制字符。'
  return ''
})
const canSubmit = computed(() => {
  if (isSaving.value || isSubmitted.value) return false
  if (isDraftMode.value) return Boolean(selectedDraft.value && !isLoadingDrafts.value && !draftsError.value)
  return canImport.value && Boolean(packageFile.value) && !isInspecting.value && !duplicateVersion.value
})
const visibilityHint = computed(() => visibility.value === 'public' ? '审核通过并上架后可在市场浏览。' : '发布后可通过群组授权分享。')
const submissionTitle = computed(() => {
  if (isDraftMode.value) return selectedDraft.value?.label || '请选择要发布的草稿'
  if (!packageFile.value || !metadata.value) return isUpdate.value && !assetId.value ? '请选择要更新的资产' : '导入并校验资产包'
  return (metadata.value.displayName || metadata.value.name) + ' · v' + metadata.value.version
})
const submissionHint = computed(() => {
  if (isDraftMode.value) return selectedDraft.value ? '提交后进入审核流程。' : ''
  if (duplicateVersion.value) return '请在包内更新版本号后重新导入。'
  if (!packageFile.value) return ''
  return isUpdate.value ? '新版本提交后进入审核。' : '保存草稿后可在「我的草稿」继续发布。'
})
const dirty = computed(() => Boolean(isInspecting.value || packageFile.value || notes.value.trim() || categoryId.value || flowId.value || customTags.value.length ||
  (!isUpdate.value && visibility.value !== 'public')))

watch([mode, assetId, draftVersionId, () => auth.user?.id], () => {
  clearPackage()
  isSubmitted.value = false
  targetInfo.value = null
  versions.value = []
  assetIdInput.value = assetId.value
  categoryId.value = undefined
  flowId.value = undefined
  notes.value = ''
  customTags.value = []
  visibility.value = 'public'
  loadTarget()
  if (mode.value === 'new') loadCategories()
}, { immediate: true })
watch([isDraftMode, () => auth.user?.id], () => {
  draftChoices.value = []
  loadDrafts()
}, { immediate: true })
watch([isUpdate, () => auth.user?.id], ([updating]) => {
  if (updating) loadAssetOptions()
}, { immediate: true })
watch(assetKeyword, (_value, _previous, onCleanup) => {
  if (!isUpdate.value) return
  const timer = window.setTimeout(loadAssetOptions, 240)
  onCleanup(() => window.clearTimeout(timer))
})
watch([assetId, canImport], () => {
  versions.value = []
  loadVersions()
}, { immediate: true })
watch(canChooseFlow, (allowed) => { if (allowed) loadFlows() }, { immediate: true })

onBeforeRouteLeave(confirmLeave)
onBeforeRouteUpdate((to, from) =>
  ['asset', 'mode', 'version'].some((key) => to.query[key] !== from.query[key]) ? confirmLeave() : true
)

// 只有会清空已导入的包或已填写内容时才提示。
function confirmLeave() {
  if (isSubmitted.value) return true
  if (isSaving.value) return false
  return !dirty.value || confirmDiscard()
}

/**
 * 切换首次发布、发布草稿和更新已有资产。
 * @param {string} nextMode 目标发布方式
 */
function handleModeChange(nextMode) {
  if (nextMode === mode.value) return
  router.replace({ query: { ...route.query, mode: nextMode === 'new' ? undefined : nextMode, asset: undefined, version: undefined } })
}

/**
 * 选中待送审的草稿版本。
 * @param {string} value 草稿选项标识
 */
function handleDraftChange(value) {
  const draft = draftChoices.value.find((item) => item.value === value)
  router.replace({ query: { ...route.query, asset: draft?.assetId, version: draft?.versionId } })
}

/**
 * 清理空白并合并重复的自定义标签。
 * @param {string[]} values 输入的标签
 */
function handleTagsChange(values) {
  customTags.value = [...new Set(values.map((tag) => tag.trim()).filter(Boolean))]
}

/**
 * 从列表或资产 ID 选择追加版本的目标资产。
 * @param {string} value 资产 ID
 */
function handleAssetChange(value) {
  const id = value.trim()
  const currentId = assetId.value
  if (id === currentId) {
    assetIdInput.value = currentId
    if (id && targetError.value) loadTarget()
    return
  }
  router.replace({ query: { ...route.query, mode: 'update', asset: id || undefined } }).then((failure) => {
    if (failure) assetIdInput.value = currentId
  })
}

// 按输入的资产 ID 查找。
function handleAssetIdSearch() {
  const id = assetIdInput.value.trim()
  if (id) handleAssetChange(id)
}

// 失效当前校验请求并清除包的展示状态。
function clearPackage() {
  packageRequest += 1
  packageFile.value = null
  metadata.value = null
  inspectingName.value = ''
  isInspecting.value = false
  isPacking.value = false
  packageError.value = ''
  submitError.value = ''
}

/**
 * 校验 ZIP，并在更新时核对资产标识与类型。
 * @param {object} input 本次导入的文件或目录
 */
async function inspect({ file, directory }) {
  if (!canImport.value || isSaving.value || isInspecting.value) return
  const requestId = ++packageRequest
  packageError.value = ''
  submitError.value = ''
  const expected = target.value
  isInspecting.value = true
  isPacking.value = Boolean(directory)
  inspectingName.value = file?.name || directory?.[0]?.webkitRelativePath?.split('/')[0] || ''
  try {
    const archive = directory ? await zipAssetDirectory(directory) : file
    if (requestId !== packageRequest) return
    if (!archive || !/\.zip$/i.test(archive.name)) throw new Error('请选择 ZIP 资产包')
    isPacking.value = false
    inspectingName.value = archive.name
    const result = await http.AssetAPI.inspect({ file: archive, expectedName: expected?.name, expectedType: expected?.assetType }, options)
    if (requestId !== packageRequest) return
    if (!result?.version || !result?.assetType || !result?.name) throw new Error('资产包校验结果不完整')
    packageFile.value = archive
    metadata.value = result
  } catch (failure) {
    if (requestId === packageRequest) {
      const detail = failure.message || '资产包校验失败'
      packageError.value = packageFile.value ? detail + '。已保留原资产包。' : detail
    }
  } finally {
    if (requestId === packageRequest) {
      isInspecting.value = false
      isPacking.value = false
      inspectingName.value = ''
    }
  }
}

/**
 * 接管上传组件的文件校验。
 * @param {File} file 用户选择的 ZIP
 */
function handleZip(file) {
  inspect({ file })
  return false
}

/** 读取目录时保留相对路径，允许再次选择同一目录。 */
function handleDirectory(event) {
  const directory = Array.from(event.target.files || [])
  event.target.value = ''
  if (directory.length) inspect({ directory })
}

/**
 * 保存资产包草稿，或提交上传包和已有草稿审核。
 * @param {boolean} draft 是否只保存草稿
 */
async function handleSave(draft) {
  if (!canSubmit.value || (draft && (!canSaveDraft.value || tagError.value))) return
  isSaving.value = true
  saveMode.value = draft ? 'draft' : 'publish'
  submitError.value = ''
  try {
    const method = draft ? http.AssetAPI.saveDraft : http.AssetAPI.publish
    const flow = !draft && canChooseFlow.value ? flowId.value : undefined
    const existingDraft = isDraftMode.value ? selectedDraft.value : null
    const payload = existingDraft ? {
      assetId: existingDraft.assetId, versionId: existingDraft.versionId, flowId: flow
    } : {
      file: packageFile.value,
      assetId: isUpdate.value ? target.value.assetId : undefined,
      visibility: isUpdate.value ? undefined : visibility.value,
      categoryId: isUpdate.value ? undefined : categoryId.value,
      changelog: notes.value.trim() || undefined,
      tags: draft ? draftTags.value : undefined,
      flowId: flow
    }
    const result = await method(payload, options)
    const savedAssetId = result?.assetId || existingDraft?.assetId
    const savedVersionId = result?.versionId || existingDraft?.versionId
    if (!savedAssetId) throw new Error('接口未返回资产标识')
    isSubmitted.value = true
    message.success(draft ? '草稿已保存' : '已提交审核')
    await router.push(draft ? draftsLink : {
      name: 'asset-manage', params: { id: savedAssetId }, query: { tab: 'versions', version: savedVersionId }
    })
  } catch (failure) {
    submitError.value = failure.message || (isDraftMode.value ? '草稿送审失败' : '提交资产包失败')
  } finally {
    isSaving.value = false
    saveMode.value = ''
  }
}
</script>

<style scoped lang="less">
.release-modes, .target-fields, .release-layout {
  display: grid;
  gap: 14px;
}

.release-modes { grid-template-columns: repeat(3, minmax(0, 1fr)); }
.target-fields { grid-template-columns: repeat(2, minmax(0, 1fr)); }

.release-layout {
  grid-template-columns: minmax(0, 1.55fr) minmax(300px, 1fr);
  align-items: start;

  &.single-column { grid-template-columns: minmax(0, 1fr); }
}

.release-choice {
  align-items: center;
  min-width: 0;
  margin: 0;
  padding: 12px 14px;
  border: 1px solid #e2e8f2;
  border-radius: 10px;

  &:hover, &.is-selected { border-color: #aac2fa; }
  &.is-selected { background: #f5f8ff; }
}

.release-choice-label {
  display: flex;
  align-items: center;
  gap: 10px;

  strong, small { display: block; }
  small { margin-top: 2px; color: #536681; }
}

.release-choice-icon, .drop-symbol {
  display: grid;
  flex: none;
  place-items: center;
  width: 34px;
  height: 34px;
  border-radius: 9px;
  background: #e9f0ff;
  color: @primary-color;
  font-size: 17px;
}

.release-target, .package-result {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid #edf1f7;
}

.target-summary {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 9px;
  background: #f5f8fd;
  overflow-wrap: anywhere;
}

.target-icon { font-size: 18px; }
.target-version { font-size: 13px; }
.version-suggestion { display: block; }

.release-package :deep(.ant-upload-drag) {
  background: #f8faff;
}

.drop-symbol {
  width: 42px;
  height: 42px;
  margin: 0 auto 8px;
  font-size: 22px;
}

.drop-title { margin: 0; font-weight: 600; }
.drop-note { margin: 3px 0 0; color: #536681; font-size: 13px; }
.has-package :deep(.ant-upload-btn) { padding-block: 10px; }

.release-footer {
  position: sticky;
  z-index: 5;
  bottom: 10px;
  margin-top: 16px;
  padding: 12px 16px;
  border: 1px solid #e2e8f2;
  border-radius: 10px;
  background: #fff;
  box-shadow: 0 4px 16px #203b6220;
  overflow-wrap: anywhere;
}

@media (max-width: 1060px) {
  .release-layout { grid-template-columns: minmax(0, 1fr); }
}
</style>
