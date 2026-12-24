<template>
  <section>
    <PageHeader :title="(!error && group?.name) || '群组详情'" :description="!error ? group?.description : undefined"
      :loading="isGroupLoading" show-back back-label="返回群组列表">
      <template v-if="canEditGroup && !error" #actions>
        <a-button :disabled="isSaving" @click="editing = { ...group }">编辑群组</a-button>
        <a-button danger :disabled="isSaving" @click="removeGroup">删除群组</a-button>
      </template>
    </PageHeader>
    <ContentState :error="error" @retry="load">
      <div v-if="group || isGroupLoading" :aria-busy="isGroupLoading">
        <MetricStrip :items="metrics" :loading="isGroupLoading" />

        <a-card :body-style="{ paddingTop: '8px' }">
          <a-tabs :active-key="tab" @change="switchTab">
            <a-tab-pane key="overview" tab="群组概览" />
            <a-tab-pane key="keys" tab="访问密钥" />
          </a-tabs>

          <template v-if="tab === 'overview'">
            <a-descriptions :column="3" bordered size="small">
              <a-descriptions-item label="群组类型">
                <a-skeleton-input v-if="isGroupLoading" active size="small" class="group-field-skeleton" />
                <template v-else>{{ optionLabel(groupTypes, group?.groupType) }}</template>
              </a-descriptions-item>
              <a-descriptions-item label="群主">
                <a-skeleton-input v-if="isGroupLoading" active size="small" class="group-field-skeleton" />
                <UserIdentity v-else :name="group?.ownerName || group?.ownerId" />
              </a-descriptions-item>
              <a-descriptions-item label="我的身份">
                <a-skeleton-input v-if="isGroupLoading" active size="small" class="group-field-skeleton" />
                <a-tag v-else-if="group?.viewerRole === 'owner'" color="blue">群主</a-tag>
                <a-tag v-else-if="group?.viewerRole === 'member'">成员</a-tag>
                <UserRoleTag v-else-if="auth.user?.role === 'SYSTEM_ADMIN'" :value="auth.user.role" />
                <span v-else>—</span>
              </a-descriptions-item>
            </a-descriptions>
          </template>

          <template v-else>
            <a-flex justify="space-between" align="center" wrap="wrap" gap="small" class="m-b-md">
              <span class="text-prompt">完整密钥仅在生成时显示一次，列表显示脱敏值。</span>
              <a-space>
                <a-button :disabled="isSaving || !group" @click="openKeyCheck">验证密钥</a-button>
                <a-button v-if="canManageKey" type="primary" :disabled="isSaving" @click="keyName = ''; showKeyForm = true">生成访问密钥</a-button>
              </a-space>
            </a-flex>
            <ContentState :loading="isGroupLoading || isLoadingKeys" :error="isGroupLoading ? null : keyListError"
              :empty="!keys.length" empty-text="暂无访问密钥" @retry="loadKeys">
              <template #loading><TableSkeleton :columns="keyColumns" :scroll="{ x: 840 }" /></template>
              <a-table row-key="accessKeyId" :data-source="keys" :columns="keyColumns" :pagination="false" :scroll="{ x: 840 }">
                <template #bodyCell="{ column, record }">
                  <code v-if="column.key === 'masked'">{{ record.keyValue }}</code>
                  <template v-else-if="column.key === 'creator'">{{ record.createdByName || record.createdBy || '—' }}</template>
                  <template v-else-if="column.key === 'lastUsed'">{{ record.lastUsedAt ? formatDate(record.lastUsedAt) : '从未使用' }}</template>
                  <template v-else-if="column.key === 'created'">{{ formatDate(record.createTime) }}</template>
                  <a-button v-else-if="column.key === 'action'" type="link" danger :disabled="isSaving" @click="removeKey(record)">删除</a-button>
                </template>
              </a-table>
            </ContentState>
          </template>
        </a-card>
      </div>
    </ContentState>

    <RecordDrawer :record="editing" title="编辑群组" :fields="fields" :saving="isSaving" @close="editing = null" @save="saveGroup" />

    <a-modal v-model:open="showKeyForm" title="生成访问密钥" ok-text="生成" :mask-closable="false" :confirm-loading="isSaving"
      :closable="!isSaving" :keyboard="!isSaving" :cancel-button-props="{ disabled: isSaving }" @ok="createKey">
      <a-form layout="vertical">
        <a-form-item label="密钥名称">
          <a-input v-model:value="keyName" :maxlength="128" placeholder="留空时使用默认名称" />
        </a-form-item>
      </a-form>
    </a-modal>

    <a-modal :open="Boolean(newKeyValue)" title="保存此次生成的密钥" :footer="null" :mask-closable="false" @cancel="newKeyValue = ''">
      <a-alert message="关闭后只能在列表查看脱敏值。" type="warning" show-icon class="m-b-md" />
      <a-input :value="newKeyValue" readonly aria-label="新生成的访问密钥" />
      <a-space class="m-t-md">
        <a-button type="primary" @click="copyText(newKeyValue)">复制密钥</a-button>
        <a-button @click="newKeyValue = ''">关闭</a-button>
      </a-space>
    </a-modal>

    <a-modal v-model:open="showKeyCheck" title="验证访问密钥" ok-text="验证" :confirm-loading="isCheckingKey" :mask-closable="false"
      :ok-button-props="{ disabled: !keyInput.trim() }" @ok="checkKey" :after-close="resetKeyCheck">
      <a-form layout="vertical">
        <a-form-item label="完整访问密钥">
          <a-input-password v-model:value="keyInput" autocomplete="off" placeholder="输入完整密钥" />
        </a-form-item>
      </a-form>
      <a-alert v-if="keyCheckError" type="error" :message="keyCheckError" show-icon />
      <template v-else-if="verifiedGrants">
        <a-alert type="success" :message="'密钥有效，当前有 ' + verifiedGrants.length + ' 条可用授权。'" show-icon />
        <a-table v-if="verifiedGrants.length" class="m-t-md" :data-source="verifiedGrants" :columns="scopeColumns"
          :row-key="(record) => record.assetId + ':' + (record.versionId || '')" :pagination="{ pageSize: 5, hideOnSinglePage: true }" size="small">
          <template #bodyCell="{ column, record }">
            <span v-if="column.key === 'version'">{{ record.versionId || '全部可用版本' }}</span>
          </template>
        </a-table>
      </template>
    </a-modal>
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { AppstoreOutlined, AuditOutlined, KeyOutlined, TeamOutlined } from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { groupTypes, optionLabel } from '../constants.js'
import { confirmAction, copyText, formatDate, useAction, useQuery } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import MetricStrip from '../components/MetricStrip.vue'
import PageHeader from '../components/PageHeader.vue'
import RecordDrawer from '../components/RecordDrawer.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import UserIdentity from '../components/UserIdentity.vue'
import UserRoleTag from '../components/UserRoleTag.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const id = computed(() => route.params.id)
const { data, error, isLoading, load } = useQuery(() => http.GroupAPI.detail({ groupId: id.value }, { silentError: true }))
const { data: keyList, error: keyListError, isLoading: isLoadingKeys, load: loadKeys } = useQuery(fetchKeys)
const { run, isSaving } = useAction()

const group = computed(() => data.value?.groupId === id.value ? data.value : null)
const isGroupLoading = computed(() => isLoading.value && !group.value)
const keys = computed(() => keyList.value?.groupId === id.value ? keyList.value.records : [])
const canEditGroup = computed(() => group.value?.viewerCanManage === true && auth.user?.permissions?.includes('group.manage'))
const canManageKey = computed(() => group.value?.viewerCanManage === true && auth.user?.permissions?.includes('group.key.manage'))
const tab = computed(() => route.query.tab === 'keys' ? 'keys' : 'overview')
const backPath = computed(() => typeof route.query.from === 'string' && /^\/groups(?:\?|$)/.test(route.query.from) ? route.query.from : '/groups')
const metrics = computed(() => [
  { key: 'members', label: '群组成员', icon: TeamOutlined, value: group.value?.memberCount },
  { key: 'grants', label: '技能授权', icon: AppstoreOutlined, tone: 'violet', value: group.value?.grantCount },
  { key: 'keys', label: '访问密钥', icon: KeyOutlined, tone: 'green', value: group.value?.keyCount },
  { key: 'pending', label: '待审批', icon: AuditOutlined, tone: 'orange', value: group.value?.pendingApprovalCount }
])

const editing = ref(null)
const showKeyForm = ref(false)
const keyName = ref('')
const newKeyValue = ref('')
const showKeyCheck = ref(false)
const keyInput = ref('')
const keyCheckError = ref('')
const verifiedGrants = ref(null)
const isCheckingKey = ref(false)
let keyCheckId = 0

const fields = [
  { key: 'name', label: '群组名称', required: true },
  { key: 'groupType', label: '群组类型', type: 'select', options: groupTypes, required: true },
  { key: 'description', label: '群组说明', type: 'textarea' }
]
const keyColumns = computed(() => [
  { title: '名称', dataIndex: 'name' }, { title: '脱敏密钥', key: 'masked', width: 190 },
  { title: '创建人', key: 'creator', width: 130 }, { title: '最近使用', key: 'lastUsed', width: 170 },
  { title: '创建时间', key: 'created', width: 170 },
  ...(canManageKey.value ? [{ title: '操作', key: 'action', width: 84 }] : [])
])
const scopeColumns = [{ title: '资产 ID', dataIndex: 'assetId' }, { title: '版本 ID', key: 'version' }]

watch(id, () => {
  editing.value = null
  showKeyForm.value = false
  newKeyValue.value = ''
  showKeyCheck.value = false
  resetKeyCheck()
  load()
}, { immediate: true })

watch([tab, () => group.value?.groupId], ([current, groupId]) => {
  if (current === 'keys' && groupId) loadKeys()
}, { immediate: true })

/** 按群组关联密钥列表响应，避免快速切换时显示上一个群组的数据。 */
async function fetchKeys() {
  const groupId = id.value
  const records = await http.GroupAPI.listKeys({ groupId }, { silentError: true })
  if (!Array.isArray(records)) throw new Error('访问密钥列表接口响应不完整')
  return { groupId, records }
}

/** 切换详情页标签并保留列表来源。 */
function switchTab(next) {
  router.replace({ query: { ...route.query, tab: next } })
}

/** 按后端返回的管理权限提交群组修改。 */
async function saveGroup(values) {
  if (!canEditGroup.value) return
  const groupId = id.value
  const result = await run(() => http.GroupAPI.update({ ...values, groupId }), '群组已更新')
  if (result && id.value === groupId) {
    editing.value = null
    await load()
  }
}

// 二次确认后删除当前群组。
function removeGroup() {
  const current = group.value
  if (!current || !canEditGroup.value) return
  confirmAction('删除「' + current.name + '」？', '群组成员、授权、审批和访问密钥将一起移除，原资产仍保留。', async () => {
    const result = await run(() => http.GroupAPI.remove({ groupId: current.groupId }), '群组已删除')
    if (result && id.value === current.groupId) await router.push(backPath.value)
  })
}

// 生成后只在当前弹窗中暂存完整密钥。
async function createKey() {
  if (!canManageKey.value) return
  const groupId = id.value
  const result = await run(() => http.GroupAPI.createKey({ groupId, name: keyName.value.trim() }), '访问密钥已生成')
  if (result && id.value === groupId) {
    showKeyForm.value = false
    newKeyValue.value = result.keyValue || ''
    await Promise.all([load(), loadKeys()])
  }
}

/** 删除选中的访问密钥并同步刷新群组计数。 */
function removeKey(key) {
  if (!canManageKey.value) return
  const groupId = id.value
  confirmAction('删除访问密钥「' + key.name + '」？', '使用此密钥的访问将立即失效。', async () => {
    const result = await run(() => http.GroupAPI.removeKey({ groupId, accessKeyId: key.accessKeyId }), '访问密钥已删除')
    if (result && id.value === groupId) await Promise.all([load(), loadKeys()])
  })
}

// 每次验证前清理上一次输入和结果。
function openKeyCheck() {
  resetKeyCheck()
  showKeyCheck.value = true
}

// 清理临时密钥并丢弃已经离开的验证请求。
function resetKeyCheck() {
  keyCheckId += 1
  keyInput.value = ''
  keyCheckError.value = ''
  verifiedGrants.value = null
  isCheckingKey.value = false
}

// 使用输入的群组密钥验证当前群组授权范围。
async function checkKey() {
  const value = keyInput.value.trim()
  if (!value || isCheckingKey.value) return
  const requestId = ++keyCheckId
  isCheckingKey.value = true
  keyCheckError.value = ''
  verifiedGrants.value = null
  keyInput.value = ''
  try {
    const result = await http.GroupAPI.authenticateKey({ keyValue: value }, { silentError: true, timeout: 15000 })
    if (requestId !== keyCheckId || !showKeyCheck.value) return
    if (!result?.authenticated) throw new Error('访问密钥验证失败。')
    if (result.groupId !== id.value) throw new Error('此密钥不属于当前群组。')
    if (!Array.isArray(result.grants)) throw new Error('密钥授权范围响应不完整。')
    verifiedGrants.value = result.grants
    await loadKeys()
  } catch (failure) {
    if (requestId === keyCheckId && showKeyCheck.value) keyCheckError.value = failure.message || '暂时无法验证访问密钥。'
  } finally {
    if (requestId === keyCheckId) isCheckingKey.value = false
  }
}
</script>

<style scoped lang="less">
.group-field-skeleton {
  width: 72px;

  :deep(.ant-skeleton-input) {
    width: 100%;
    min-width: 0;
  }
}
</style>
