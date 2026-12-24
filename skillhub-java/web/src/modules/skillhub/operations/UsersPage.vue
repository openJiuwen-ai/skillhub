<template>
  <section>
    <PageHeader title="用户管理" description="按来源、角色和状态查找账号，管理平台访问权限。" />
    <a-card>
      <a-flex align="center" wrap="wrap" gap="small" class="m-b-md">
        <a-input-search v-model:value="keyword" placeholder="搜索姓名或账号" allow-clear class="!w-[240px]" @search="search({ keyword })" />
        <a-select :value="filters.role || undefined" :options="roles" placeholder="角色" allow-clear class="w-[132px]" @change="search({ role: $event })" />
        <a-select :value="filters.status || undefined" :options="statuses" placeholder="状态" allow-clear class="w-[120px]" @change="search({ status: $event })" />
        <a-button v-if="filters.keyword || filters.role || filters.status" @click="search({ keyword: '', role: '', status: '' })">清除筛选</a-button>
      </a-flex>
      <ContentState :loading="isLoading" :error="error" :empty="!data?.records?.length" empty-text="未找到符合条件的用户" @retry="load">
        <template #loading><TableSkeleton :columns="columns" :scroll="{ x: 860 }" /></template>
        <a-table row-key="id" :columns="columns" :data-source="data?.records || []" :pagination="false" :scroll="{ x: 860 }">
          <template #bodyCell="{ column, record }">
            <a-space v-if="column.key === 'name'">
              <UserIdentity :name="record.name || record.login" />
              <a-tag v-if="record.id === session.user?.id">当前账号</a-tag>
            </a-space>
            <template v-else-if="column.key === 'provider'">{{ providerNames[record.provider] || record.provider }}</template>
            <UserRoleTag v-else-if="column.key === 'role'" :value="record.role" />
            <StatusTag v-else-if="column.key === 'status'" :value="record.status" />
            <template v-else-if="column.key === 'action'">
              <a-tooltip v-if="record.id === session.user?.id" title="请使用另一管理员账号修改此账号">
                <span class="text-prompt">—</span>
              </a-tooltip>
              <a-space v-else :size="4">
                <a-button type="link" size="small" :disabled="isSavingRole || isSavingStatus" @click="edit(record)">编辑角色</a-button>
                <a-button type="link" size="small" :danger="record.status === 'active'" :disabled="isSavingRole || isSavingStatus"
                  @click="handleChangeStatus(record)">
                  {{ record.status === 'active' ? '停用' : '启用' }}
                </a-button>
              </a-space>
            </template>
          </template>
        </a-table>
      </ContentState>
      <a-pagination v-if="data?.total" :current="data.pageNum" :page-size="data.pageSize" :total="data.total" class="flex justify-end m-t-md"
        @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />
    </a-card>
    <RecordDrawer :record="editing" :title="editing?.name ? '编辑 ' + editing.name : '编辑用户'" :fields="fields" :saving="isSavingRole"
      allow-next @close="editing = null" @save="save" />
  </section>
</template>

<script setup>
import { watch } from 'vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { providerNames, roles } from '../constants.js'
import { confirmAction, readPage, readSequence, useAction, useListState, useQuery, useSequenceEditor } from '../use-workspace.js'
import ContentState from '../components/ContentState.vue'
import TableSkeleton from '../components/TableSkeleton.vue'
import PageHeader from '../components/PageHeader.vue'
import RecordDrawer from '../components/RecordDrawer.vue'
import StatusTag from '../components/StatusTag.vue'
import UserIdentity from '../components/UserIdentity.vue'
import UserRoleTag from '../components/UserRoleTag.vue'

const session = useAuthStore()
const { filters, keyword, update, search } = useListState({ keyword: '', role: '', status: '', pageNum: 1, pageSize: 10 })
const statuses = [{ value: 'active', label: '启用' }, { value: 'disabled', label: '停用' }]
const fields = [
  { key: 'login', label: '账号', disabled: true },
  { key: 'role', type: 'select', label: '角色', options: roles, required: true }
]
const columns = [
  { title: '姓名', key: 'name', width: 230 }, { title: '账号', dataIndex: 'login' }, { title: '来源', key: 'provider', width: 130 },
  { title: '角色', key: 'role', width: 140 }, { title: '状态', key: 'status', width: 100 }, { title: '操作', key: 'action', width: 170 }
]
const { data, isLoading, error, load } = useQuery(() => readPage(fetchUsers, filters.value, { silentError: true }))
const { isSaving: isSavingStatus, run } = useAction()
const { editing, edit, save, isSaving: isSavingRole } = useSequenceEditor({
  saveRecord: ({ id, role }) => http.AuthAPI.updateUserRole({ userId: id, role }),
  fetchRows: () => readSequence(fetchUsers, filters.value),
  reload: load,
  isEditable: ({ id }) => id !== session.user?.id
})
watch(filters, load, { immediate: true })

/** 将用户 ID 映射到通用表格和编辑抽屉的行标识。 */
async function fetchUsers(params, options) {
  const page = await http.AuthAPI.users(params, options)
  if (!Array.isArray(page?.records)) throw new Error('用户列表接口响应不完整')
  return { ...page, records: page.records.map((user) => ({ ...user, id: user.userId })) }
}

/** 独立提交账号状态变更，避免将角色与状态当作一次保存。 */
function handleChangeStatus(user) {
  const disabling = user.status === 'active'
  const label = disabling ? '停用' : '启用'
  const detail = disabling ? '停用后，该账号现有的登录会话将立即失效。' : '启用后，该账号可以重新登录。'
  confirmAction(label + '「' + (user.name || user.login) + '」？', detail, async () => {
    const result = await run(() => http.AuthAPI.updateUserStatus({
      userId: user.userId,
      status: disabling ? 'disabled' : 'active'
    }), '账号已' + label)
    if (result) await load()
  })
}
</script>
