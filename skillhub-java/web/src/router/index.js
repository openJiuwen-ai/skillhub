import { createRouter, createWebHashHistory } from 'vue-router'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { captureOAuthCallback } from '@/utils/oauth.js'

const loadAsset = () => import('@/modules/skillhub/assets/AssetDetail.vue')
const loadConsole = () => import('@/modules/skillhub/operations/OperationsPage.vue')
const loadState = () => import('@/modules/skillhub/RouteState.vue')

export const constantRoutes = [
  { path: '/', redirect: { name: 'dashboard' } },
  { path: '/dashboard', name: 'dashboard', component: () => import('@/modules/skillhub/DashboardPage.vue'), meta: { title: '总览' } },
  { path: '/market', name: 'market', component: () => import('@/modules/skillhub/assets/MarketPage.vue'), meta: { title: '资产市场' } },
  { path: '/asset/:id', name: 'asset-detail', component: loadAsset, meta: { title: '资产详情', breadcrumbParent: 'market', requiresAuth: true } },
  { path: '/publish', name: 'publish', component: () => import('@/modules/skillhub/assets/PublishPage.vue'), meta: { title: '发布资产', requiresAuth: true } },
  { path: '/manage/:id', name: 'asset-manage', component: loadAsset, meta: { title: '资产管理', breadcrumbParent: 'profile', requiresAuth: true } },
  { path: '/profile', name: 'profile', component: () => import('@/modules/skillhub/operations/ProfilePage.vue'), meta: { title: '个人中心', requiresAuth: true } },
  { path: '/moderation', name: 'moderation', component: () => import('@/modules/skillhub/review/ModerationPage.vue'), meta: { title: '审核工作台', requiresAuth: true, permission: 'moderation.review' } },
  { path: '/groups', name: 'groups', component: () => import('@/modules/skillhub/groups/GroupsPage.vue'), meta: { title: '群组', requiresAuth: true } },
  { path: '/group/:id', name: 'group-detail', component: () => import('@/modules/skillhub/groups/GroupDetail.vue'), meta: { title: '群组详情', breadcrumbParent: 'groups', requiresAuth: true } },
  { path: '/notifications', name: 'notifications', component: () => import('@/modules/skillhub/operations/NotificationsPage.vue'), meta: { title: '通知中心', requiresAuth: true } },
  { path: '/stats', name: 'stats', component: loadConsole, meta: { title: '统计看板', requiresAuth: true, permission: 'stats.view' } },
  { path: '/audit', name: 'audit', component: loadConsole, meta: { title: '审计日志', requiresAuth: true, permission: 'audit.view' } },
  { path: '/users', name: 'users', component: () => import('@/modules/skillhub/operations/UsersPage.vue'), meta: { title: '用户管理', requiresAuth: true, requiresAdmin: true } },
  { path: '/system', name: 'system', component: () => import('@/modules/skillhub/operations/SystemPage.vue'), meta: { title: '系统管理', requiresAuth: true, requiresAdmin: true } },
  { path: '/admin/review-flows', name: 'review-flows', component: () => import('@/modules/skillhub/review/ReviewFlowsPage.vue'), meta: { title: '审核流程配置', requiresAuth: true, permission: 'review_flow.manage' } },
  { path: '/login', name: 'login', component: () => import('@/modules/login/index.vue'), meta: { title: '登录', standalone: true } },
  { path: '/auth-unavailable', name: 'auth-unavailable', component: () => import('@/modules/route-placeholder/index.vue'), meta: { title: '暂时无法验证访问权限', standalone: true } },
  { path: '/denied', name: 'denied', component: loadState, meta: { title: '无权访问', status: '403', description: '当前账号没有访问该页面的权限。' } },
  { path: '/:pathMatch(.*)*', name: 'not-found', component: loadState, meta: { title: '页面不存在', status: '404', description: '请检查页面地址。' } }
]

captureOAuthCallback()

const router = createRouter({
  history: createWebHashHistory(import.meta.env.BASE_URL),
  routes: constantRoutes,
  scrollBehavior: (to, from, savedPosition) => savedPosition || (to.path !== from.path ? { left: 0, top: 0 } : undefined)
})

router.beforeEach(async (to) => {
  if (to.meta.standalone) return
  const session = useAuthStore()
  const login = { name: 'login', query: { redirect: to.fullPath } }

  try {
    const user = await session.restoreUser()
    if (to.meta.requiresAuth && !user) return login
    if (to.meta.permission && !user?.permissions?.includes(to.meta.permission)) return { name: 'denied' }
    if (to.meta.requiresAdmin) {
      const allowed = await session.checkAdminEntry()
      if (!session.user) return login
      if (!allowed) return { name: 'denied' }
    } else if (user && session.adminAccess === null) {
      // 业务页面无需等待管理菜单的判定。
      session.checkAdminEntry().catch(() => {})
    }
  } catch {
    if (to.meta.requiresAuth) return { name: 'auth-unavailable', query: { redirect: to.fullPath } }
  }
})

router.afterEach((to, _from, failure) => {
  if (!failure) document.title = to.meta.title || 'SkillHub'
})

export function setupRouter(app) {
  app.use(router)
}

export default router
