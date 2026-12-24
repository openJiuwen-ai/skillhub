<template>
  <section>
    <PageHeader title="群组" description="查看私有群组、访问权限与群组密钥。">
      <template #actions><a-button v-if="canEditGroups" type="primary" @click="edit()"><PlusOutlined /> 创建群组</a-button></template>
    </PageHeader>
    <a-card :body-style="{ padding: '16px 20px' }" class="m-b-md">
      <a-flex wrap="wrap" justify="space-between" align="center" gap="small">
        <FilterPills label="群组范围" :value="scope" :options="scopes" @change="search({ scope: $event, groupType: '' })" />
        <a-input-search v-model:value="keyword" placeholder="搜索群组名称或说明" class="!w-[260px]" allow-clear @search="search({ keyword })" />
      </a-flex>
      <a-flex class="group-tools" wrap="wrap" gap="small" align="center" justify="space-between">
        <FilterPills label="群组类型" :value="filters.groupType" :options="types" @change="search({ groupType: $event })" />
        <a-button v-if="filtered" type="link" @click="reset">清除筛选</a-button>
      </a-flex>
    </a-card>
    <ContentState :loading="isLoading" :error="error" :empty="!data?.records?.length"
      :empty-text="filtered ? '没有匹配的群组' : '暂无群组'" @retry="load">
      <template #empty>
        <a-button v-if="filtered" @click="reset">清除筛选</a-button>
        <a-button v-else-if="canEditGroups" type="primary" @click="edit()">创建群组</a-button>
      </template>
      <template #loading>
        <div class="group-grid">
          <a-card v-for="index in 4" :key="index"><a-skeleton active avatar :paragraph="{ rows: 2 }" /></a-card>
        </div>
      </template>
      <div class="group-grid">
        <article v-for="group in data?.records" :key="group.id" class="group-tile" @click="router.push(destination(group))">
          <a-flex align="center" gap="12">
            <span class="group-symbol" :class="group.groupType"><component :is="symbols[group.groupType] || TeamOutlined" /></span>
            <div class="flex-1 min-w-0">
              <router-link class="group-name" :to="destination(group)" @click.stop>{{ group.name }}</router-link>
              <a-flex :gap="8" align="center" wrap="wrap" class="text-prompt text-xs">
                {{ optionLabel(groupTypes, group.groupType) }}
                <span v-if="group.viewerRole === 'owner'" class="text-brand"><CrownOutlined /> 我是群主</span>
                <span v-else>群主 {{ group.ownerName || '—' }}</span>
              </a-flex>
            </div>
            <a-button v-if="canEditGroups && group.viewerCanManage" type="text" @click.stop="edit(group)"><EditOutlined /> 编辑</a-button>
          </a-flex>
          <p v-if="group.description" :title="group.description">{{ group.description }}</p>
          <a-flex wrap="wrap" gap="small" align="center" class="group-meta">
            <span><TeamOutlined /> {{ group.memberCount }} 位成员</span>
            <span><AppstoreOutlined /> {{ group.grantCount }} 条授权</span>
          </a-flex>
          <a-flex align="center" justify="space-between" class="group-foot">
            <span :title="formatDate(group.updateTime)">更新于 {{ formatDate(group.updateTime).slice(0, 10) }}</span>
            <router-link :to="destination(group)" @click.stop>进入群组 <ArrowRightOutlined /></router-link>
          </a-flex>
        </article>
      </div>
    </ContentState>
    <a-pagination v-if="data?.total" show-size-changer class="flex justify-end m-t-md" :total="data.total" :current="data.pageNum"
      :page-size="data.pageSize" :page-size-options="['8','16','32']" :show-total="total => '共 ' + total + ' 个群组'"
      @change="(pageNum, pageSize) => update({ pageNum, pageSize })" />

    <RecordDrawer :record="editing" :title="editing?.id ? '编辑群组' : '创建群组'" :fields="fields" :saving="isSaving"
      allow-next @close="editing = null" @save="save" />
  </section>
</template>

<script setup>
import { ApiOutlined, AppstoreOutlined, ArrowRightOutlined, CrownOutlined, EditOutlined, RobotOutlined, TeamOutlined, PlusOutlined } from '@ant-design/icons-vue'
import FilterPills from '../components/FilterPills.vue'
import { computed, watch } from 'vue'
import { useRouter } from 'vue-router'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { groupTypes, optionLabel } from '../constants.js'
import { readPage, formatDate, readSequence, useListState, useQuery, useSequenceEditor } from '../use-workspace.js'
import PageHeader from '../components/PageHeader.vue'
import ContentState from '../components/ContentState.vue'
import RecordDrawer from '../components/RecordDrawer.vue'

const auth = useAuthStore()
const router = useRouter()
const { route, filters, keyword, update, search } = useListState({ scope: 'mine', keyword: '', groupType: '', pageNum: 1, pageSize: 8 })
const symbols = { app: ApiOutlined, user: TeamOutlined, agent: RobotOutlined }
const canEditGroups = computed(() => auth.user?.permissions?.includes('group.manage'))
const isSystemAdmin = computed(() => auth.user?.role === 'SYSTEM_ADMIN')
const scope = computed(() => !isSystemAdmin.value && filters.value.scope === 'managed' ? 'managed' : 'mine')
const filtered = computed(() => Boolean(filters.value.keyword || filters.value.groupType))
const scopes = computed(() => isSystemAdmin.value ? [{ value: 'mine', label: '全部群组' }] : [
  { value: 'mine', label: '我加入的' },
  { value: 'managed', label: '我管理的' }
])
const types = [{ value: '', label: '全部类型' }, ...groupTypes]

const fields = [
  { key: 'name', label: '群组名称', required: true },
  { key: 'groupType', label: '群组类型', type: 'select', options: groupTypes, initial: 'user', required: true },
  { key: 'description', label: '群组说明', type: 'textarea' }
]
const { data, error, isLoading, load } = useQuery(() => readPage(fetchGroups, filters.value, { silentError: true }))
const { editing, edit, save, isSaving } = useSequenceEditor({
  saveRecord: ({ id, ...values }) => id ? http.GroupAPI.update({ ...values, groupId: id }) : http.GroupAPI.create(values),
  fetchRows: () => readSequence(fetchGroups, filters.value),
  reload: load,
  isEditable: (row) => canEditGroups.value && row.viewerCanManage === true
})

watch([filters, scope], load, { immediate: true })

/** 用后端群组 ID 作为通用编辑抽屉的记录标识。 */
async function fetchGroups(params, options) {
  const page = await http.GroupAPI.list({ ...params, scope: scope.value }, options)
  if (!Array.isArray(page?.records)) throw new Error('群组列表接口响应不完整')
  return { ...page, records: page.records.map((group) => ({ ...group, id: group.groupId })) }
}

// 清除搜索条件，保留当前查询范围。
function reset() {
  keyword.value = ''
  search({ keyword: '', groupType: '' })
}

/** 从详情页返回时保留筛选与页码。 */
function destination(group) {
  return { name: 'group-detail', params: { id: group.groupId }, query: { from: route.fullPath } }
}
</script>

<style scoped lang="less">
.group-tools, .group-foot {
  margin-top: 14px;
  padding-top: 14px;
  border-top: 1px solid #edf1f7;
}
.group-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(345px, 100%), 1fr));
  gap: 16px;
}
.group-tile {
  cursor: pointer;
  display: flex;
  flex-direction: column;
  padding: 20px;
  border-radius: 15px;
  border: 1px solid #e2e8f3;
  background: #fff;
  transition: box-shadow .16s, border-color .16s;
  &:hover, &:focus-within { border-color: #aac5ff; box-shadow: 0 6px 20px rgb(31 81 152 / 7%); }
  p {
    margin: 16px 0;
    color: #53637c;
    overflow: hidden;
    display: -webkit-box;
    -webkit-box-orient: vertical;
    -webkit-line-clamp: 2;
    overflow-wrap: anywhere;
  }
}
.group-name {
  display: block;
  margin-bottom: 3px;
  font-size: 17px;
  font-weight: 650;
  overflow-wrap: anywhere;
  color: #182b4a;
  &:hover { color: @primary-color; }
}
.group-symbol {
  display: grid;
  place-items: center;
  width: 46px;
  height: 46px;
  flex: none;
  font-size: 23px;
  border-radius: 14px;
  color: #315fd7;
  background: #eaf1ff;
  &.agent { color: #7152c9; background: #f1ecff; }
  &.app { color: #117c79; background: #e2f6f3; }
}
.group-meta {
  margin-top: auto;
  span { color: #415676; font-size: 13px; padding: 3px 6px; border-radius: 6px; background: #f5f7fb; }
}
.group-foot { font-size: 13px; color: #64748b; }
@media (min-width: 1181px) {
  .group-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
