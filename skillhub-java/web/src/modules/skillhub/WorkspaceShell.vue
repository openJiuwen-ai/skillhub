<template>
  <a-layout class="workspace">
    <a-layout-sider
      id="workspace-sidebar"
      v-model:collapsed="isSidebarCollapsed"
      :width="224"
      :collapsed-width="80"
      :trigger="null"
      theme="light"
      breakpoint="lg"
      class="workspace-sidebar"
      :class="{ 'is-collapsed': isSidebarCollapsed }"
    >
      <router-link class="shell-brand" :to="{ name: 'dashboard' }" aria-label="SkillHub 总览">
        <img :src="skillHubMark" class="shell-mark" alt="" />
        <span v-if="!isSidebarCollapsed" class="shell-wordmark">
          <span class="shell-brand-name">SkillHub</span>
          <span class="shell-brand-caption">openJiuwen</span>
        </span>
      </router-link>

      <nav class="sidebar-navigation" aria-label="主导航">
        <a-menu mode="inline" :selected-keys="[activeSection]" @click="handleNavigation">
          <a-menu-item v-for="item in visibleItems" :key="item.name" :title="item.accessibleLabel" :aria-label="item.accessibleLabel">
            <template #icon>
              <a-badge v-if="isSidebarCollapsed && item.task?.count" :count="item.task.count" class="sidebar-task-badge" size="small">
                <component :is="item.icon" aria-hidden="true" />
              </a-badge>
              <component :is="item.icon" v-else aria-hidden="true" />
            </template>
            <span class="sidebar-item-label">
              {{ item.title }}
              <a-badge v-if="!isSidebarCollapsed && item.task?.count" :count="item.task.count" size="small" />
            </span>
          </a-menu-item>
        </a-menu>
      </nav>
    </a-layout-sider>

    <a-layout class="workspace-body">
      <a-layout-header class="workspace-header">
        <a-flex class="shell-inner" align="center" justify="space-between" :gap="12">
          <a-flex align="center" :gap="8">
            <a-tooltip :title="isSidebarCollapsed ? '展开侧栏' : '收起侧栏'">
              <a-button
                type="text"
                class="sidebar-toggle"
                :aria-label="isSidebarCollapsed ? '展开侧栏' : '收起侧栏'"
                :aria-expanded="!isSidebarCollapsed"
                aria-controls="workspace-sidebar"
                @click="isSidebarCollapsed = !isSidebarCollapsed"
              >
                <MenuUnfoldOutlined v-if="isSidebarCollapsed" />
                <MenuFoldOutlined v-else />
              </a-button>
            </a-tooltip>
            <a-breadcrumb class="shell-breadcrumb" role="navigation" aria-label="面包屑">
              <a-breadcrumb-item>
                <router-link :to="{ name: 'dashboard' }">SkillHub</router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item v-if="parentBreadcrumb">
                <router-link :to="parentBreadcrumb.to">{{ parentBreadcrumb.title }}</router-link>
              </a-breadcrumb-item>
              <a-breadcrumb-item aria-current="page">{{ route.meta.title }}</a-breadcrumb-item>
            </a-breadcrumb>
          </a-flex>

          <a-flex class="shell-actions" align="center" :gap="6">
            <template v-if="user">
              <a-button type="primary" @click="router.push({ name: 'publish' })"><PlusOutlined />发布资产</a-button>
              <NotificationBell :key="user.id" :unread="unread" @refresh-unread="loadUnread" />
              <a-dropdown v-model:open="isAccountMenuOpen" trigger="hover" placement="bottomRight">
                <a-button type="text" class="shell-account" aria-label="账号菜单" aria-haspopup="menu"
                  :aria-expanded="isAccountMenuOpen" @click="isAccountMenuOpen = true" @keydown.esc.stop="isAccountMenuOpen = false">
                  <a-avatar :size="24" class="shell-avatar">{{ user.name.charAt(0) }}</a-avatar>
                  <span class="shell-user-name" :title="user.name">{{ user.name }}</span>
                  <DownOutlined aria-hidden="true" />
                </a-button>
                <template #overlay>
                  <a-menu @click="isAccountMenuOpen = false">
                    <a-menu-item disabled>{{ optionLabel(roles, user.role) }}</a-menu-item>
                    <a-menu-item><router-link :to="{ name: 'profile' }">个人中心</router-link></a-menu-item>
                    <a-menu-item><router-link :to="{ name: 'login', query: { redirect: route.fullPath } }">切换账号</router-link></a-menu-item>
                    <a-menu-item @click="handleLogout">退出登录</a-menu-item>
                  </a-menu>
                </template>
              </a-dropdown>
            </template>
            <template v-else>
              <a-flex align="center" class="shell-account">
                <a-avatar :size="24" class="shell-avatar" aria-hidden="true">
                  <template #icon><UserOutlined /></template>
                </a-avatar>
                <span class="shell-user-name">访客</span>
              </a-flex>
              <a-button type="primary" @click="router.push({ name: 'login', query: { redirect: route.fullPath } })">登录</a-button>
            </template>
          </a-flex>
        </a-flex>
      </a-layout-header>

      <a-layout-content class="workspace-main">
        <slot />
      </a-layout-content>
    </a-layout>
  </a-layout>
</template>

<script setup>
import { computed, provide, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  AppstoreOutlined, BarChartOutlined, DashboardOutlined, DownOutlined,
  FileProtectOutlined, FileTextOutlined, MenuFoldOutlined, MenuUnfoldOutlined, PlusOutlined,
  SafetyCertificateOutlined, SettingOutlined, TeamOutlined, UserOutlined
} from '@ant-design/icons-vue'
import http from '@/http/index.js'
import skillHubMark from '@/assets/skillhub-mark.svg?no-inline'
import { useAuthStore } from '@/store/modules/auth.store.js'
import NotificationBell from './operations/NotificationBell.vue'
import { notificationReadKey } from './operations/notification-types.js'
import { optionLabel, roles } from './constants.js'
import { reviewQueueKey, scanServicesLocation } from './review/review-data.js'
import { parentBreadcrumbKey, publishParentLocation, useQuery } from './use-workspace.js'

const route = useRoute()
const router = useRouter()
const session = useAuthStore()
const user = computed(() => session.user)
const isSidebarCollapsed = ref(false)
const isAccountMenuOpen = ref(false)
const { data: unreadResult, load: loadUnread } = useQuery(async () => {
  const userId = user.value?.id
  const result = await http.OperationsAPI.unread({}, { silentError: true, timeout: 10000 })
  return { userId, count: result?.unreadCount || 0 }
})
const unread = computed(() => unreadResult.value?.userId === user.value?.id ? unreadResult.value?.count || 0 : 0)
const notificationReadRevision = ref(0)
provide(notificationReadKey, { revision: notificationReadRevision, markRead: markNotificationsRead })
const { data: reviewCount, load: loadReviewCount } = useQuery(async () => {
  const userId = user.value?.id
  const result = await http.ReviewAPI.list({ pageNum: 1, pageSize: 1 }, { silentError: true, timeout: 10000 })
  return { userId, count: result.total }
})
const canReview = computed(() => user.value?.permissions?.includes('moderation.review'))
const reviewTask = computed(() => canReview.value && reviewCount.value?.userId === user.value?.id
  ? { label: '待审核', path: '/moderation', count: reviewCount.value?.count || 0 }
  : null)
const tasks = computed(() => new Map(reviewTask.value ? [['moderation', reviewTask.value]] : []))
provide(reviewQueueKey, { task: reviewTask, refresh: loadReviewCount })

const sidebarItems = [
  { name: 'dashboard', icon: DashboardOutlined },
  { name: 'market', icon: AppstoreOutlined },
  { name: 'groups', icon: TeamOutlined },
  { name: 'moderation', icon: SafetyCertificateOutlined },
  { name: 'stats', icon: BarChartOutlined },
  { name: 'audit', icon: FileTextOutlined },
  { name: 'users', icon: UserOutlined },
  { name: 'review-flows', icon: FileProtectOutlined },
  { name: 'system', icon: SettingOutlined }
].map((item) => ({ ...item, ...router.resolve({ name: item.name }).meta }))

const visibleItems = computed(() => sidebarItems
  .filter(({ requiresAuth, requiresAdmin, permission }) =>
    (!requiresAuth || user.value) && (!requiresAdmin || session.adminAccess === true) &&
    (!permission || user.value?.permissions?.includes(permission)))
  .map((item) => {
    const task = tasks.value.get(item.name)
    return { ...item, task, accessibleLabel: task?.count ? item.title + '，' + task.label + ' ' + task.count + ' 条' : item.title }
  })
)

const parentBreadcrumb = computed(() => {
  if (route.name === 'publish') {
    const to = publishParentLocation(route.query)
    return { name: to.name, title: router.resolve(to).meta.title, to }
  }
  if (route.name === 'review-flows' && typeof route.query.endpoint === 'string' && route.query.endpoint &&
    session.adminAccess === true && user.value?.permissions?.includes('system.config')) {
    return { name: 'system', title: '扫描服务', to: scanServicesLocation(route.query) }
  }

  const name = route.meta.breadcrumbParent
  if (!name) return null

  const parent = router.resolve({ name })
  const from = route.query.from
  // 仅恢复指向上级页面的站内来源，保留原列表的查询条件。
  const source = typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') && !from.includes('\\')
    ? router.resolve(from)
    : null
  if (route.name === 'asset-detail' &&
    (source?.name === 'profile' && user.value ||
      ['stats', 'dashboard'].includes(source?.name) && visibleItems.value.some((item) => item.name === source.name))) {
    return { name: source.name, title: source.meta.title, to: source.fullPath }
  }
  return { name, title: parent.meta.title, to: source?.name === name ? source.fullPath : { name } }
})

provide(parentBreadcrumbKey, parentBreadcrumb)

const activeSection = computed(() => parentBreadcrumb.value?.name || route.name)

watch(() => user.value?.id, (id, previous, onCleanup) => {
  unreadResult.value = null
  if (!id) return

  loadUnread()
  const timer = window.setInterval(() => {
    if (!document.hidden) loadUnread()
  }, 30000)
  onCleanup(() => window.clearInterval(timer))
}, { immediate: true })

watch([() => user.value?.id, canReview, () => route.name], ([id, allowed]) => {
  if (id && allowed) loadReviewCount()
  else reviewCount.value = null
}, { immediate: true })



/**
 * 保存当前账户的已读状态，成功后刷新列表和铃铛计数。
 * @param {object} data 已读范围
 */
async function markNotificationsRead(data) {
  const userId = user.value?.id
  if (!userId) return false
  try {
    await http.OperationsAPI.markNotificationsRead(data)
    if (user.value?.id !== userId) return false
    notificationReadRevision.value += 1
    loadUnread()
    return true
  } catch (error) {
    console.error('标记通知已读失败', error.message)
    return false
  }
}

/**
 * 从详情进入上级栏目时，沿用面包屑的返回地址。
 */
function handleNavigation({ key }) {
  const parent = parentBreadcrumb.value
  const task = tasks.value.get(key)
  const destination = task?.count ? task.path : { name: key }
  router.push(key === parent?.name ? parent.to : destination)
}

watch(() => session.token, (token, previous) => {
  if (!token && previous && route.meta.requiresAuth) {
    router.replace({ name: 'login', query: { redirect: route.fullPath } })
  }
})

// 当前接口契约没有登出端点，退出只清除本地会话。
async function handleLogout() {
  const failure = await router.push({ name: 'login' })
  if (!failure) session.clearSession()
}
</script>

<style scoped lang="less">
.workspace {
  --workspace-header-height: 56px;
  min-height: 100vh;
  background: #f5f7fb;
}

.workspace-sidebar {
  position: sticky;
  top: 0;
  height: 100vh;
  border-inline-end: 1px solid #e7ebf3;

  :deep(.ant-layout-sider-children) {
    display: flex;
    flex-direction: column;
  }

  :deep(.ant-menu) {
    border-inline-end: 0;
    background: transparent;
  }

  :deep(.ant-menu-inline-collapsed) {
    width: 100%;
  }
}

.shell-brand {
  display: flex;
  align-items: center;
  min-height: 56px;
  padding: 0 16px;
  gap: 10px;
  color: #172540;
}

.is-collapsed .shell-brand {
  justify-content: center;
  padding: 0;
}

.shell-wordmark {
  display: grid;
  gap: 2px;
  white-space: nowrap;
}

.shell-brand-name {
  color: #172540;
  font-size: 17px;
  font-weight: 800;
  line-height: 20px;
}

.shell-brand-caption {
  color: #61728c;
  font-size: 12px;
  line-height: 15px;
}

.shell-mark {
  flex: none;
  width: 36px;
  height: 36px;
}

.sidebar-navigation {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 8px 0;
}

.sidebar-task-badge :deep(.ant-badge-count) {
  top: 4px;
  inset-inline: calc(100% + 2px) auto;
  transform: none;
  padding-inline: 2px;
  font-size: 11px;
}

.sidebar-item-label {
  display: inline-flex;
  width: 100%;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.workspace-body {
  min-width: 0;
  background: inherit;
}

.workspace-header {
  position: sticky;
  z-index: 20;
  top: 0;
  display: flex;
  align-items: center;
  height: var(--workspace-header-height);
  padding: 0 16px 0 8px;
  border-bottom: 1px solid #e7ebf3;
  background: #fff;
  line-height: inherit;
}

.shell-inner {
  width: 100%;

  :deep(.ant-btn) {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    padding-block: 0;
  }

  :deep(.anticon),
  :deep(.ant-badge) {
    display: inline-flex;
    align-items: center;
    line-height: 1;
  }
}

.sidebar-toggle {
  flex: none;
  width: 34px;
  padding-inline: 0;
  color: #4a5872;
  font-size: 16px;
}

.shell-account {
  gap: 6px;
  padding-inline: 6px;
}

.shell-user-name {
  max-width: 10em;
  overflow: hidden;
  text-overflow: ellipsis;
}

.shell-breadcrumb {
  white-space: nowrap;

  a {
    color: #52637c;

    &:hover {
      color: @primary-color;
    }
  }

  [aria-current='page'] {
    color: #172540;
    font-weight: 600;
  }
}

.shell-actions {
  flex: none;
  white-space: nowrap;
}

.shell-avatar {
  background: #e9efff;
  color: #2458d6;
}

.workspace-main {
  width: 100%;
  max-width: 1504px;
  margin: 0 auto;
  padding: 24px 32px;

  :deep(.ant-table-cell) {
    overflow-wrap: anywhere;

    p {
      margin-bottom: 0;
    }

    .ant-btn-link {
      height: auto;
      min-height: 32px;
      padding-inline: 0;
      white-space: normal;
      text-align: start;
      overflow-wrap: anywhere;
    }
  }
}

@media (max-width: 1180px) {
  .workspace-main { padding: 24px 20px; }
}
</style>
