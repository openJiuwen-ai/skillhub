<template>
  <main class="login-page">
    <aside class="login-hero" aria-label="SkillHub">
      <div class="brand">
        <span class="brand-mark"><AppstoreFilled aria-hidden="true" /></span>
        <div>
          <span class="brand-name">SkillHub</span>
          <p class="brand-description">发现、发布和共享 Skill 与 Agent 资产。</p>
        </div>
      </div>
    </aside>

    <section class="login-panel" aria-labelledby="login-title">
      <div class="login-content">
        <header class="login-header">
          <h1 id="login-title">登录 SkillHub</h1>
          <p>选择账户，继续授权登录。</p>
        </header>

        <a-alert v-if="loginError" class="login-alert" :message="loginError" type="error" show-icon />
        <a-alert v-else-if="loginNotice" class="login-alert" :message="loginNotice" type="info" show-icon />

        <div v-if="isCallbackSent" class="callback-status" role="status">
          已返回授权结果，请切回原来的 SkillHub 窗口。
        </div>

        <div
          v-else-if="isCompleting"
          class="callback-status"
          role="status"
          aria-live="polite"
        >
          <a-spin size="small" />
          <span>正在完成授权登录…</span>
        </div>

        <a-flex v-else-if="authorizingProvider" class="callback-status" align="center" justify="space-between" gap="small">
          <span role="status">请在新窗口完成 {{ providerName }} 授权。</span>
          <a-button type="link" size="small" @click="handleCancel">取消等待</a-button>
        </a-flex>

        <a-empty v-else-if="!visibleProviders.length" description="当前没有启用的登录方式" />

        <div v-else class="provider-list">
          <a-button
            v-for="provider in visibleProviders"
            :key="provider.id"
            block
            class="provider-button"
            @click="handleAuthorize(provider.id)"
          >
            <template #icon>
              <span class="provider-icon" :class="'provider-icon--' + provider.id">
                <component :is="provider.icon" aria-hidden="true" />
              </span>
            </template>
            <span class="provider-label">使用 {{ provider.name }} 登录</span>
            <ArrowRightOutlined class="provider-arrow" aria-hidden="true" />
          </a-button>
        </div>

        <footer v-if="!isCallbackSent && !isCompleting && !authorizingProvider" class="guest-footer">
          <a-button type="text" class="guest-browse" @click="handleGuest">
            <CompassOutlined aria-hidden="true" />
            <span>以访客身份浏览</span>
          </a-button>
        </footer>
      </div>
    </section>
  </main>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ApiOutlined,
  AppstoreFilled,
  ArrowRightOutlined,
  CodeOutlined,
  CompassOutlined,
  GithubOutlined
} from '@ant-design/icons-vue'
import http from '@/http/index.js'
import { useAuthStore } from '@/store/modules/auth.store.js'
import { useSiteConfigStore } from '@/store/modules/site-config.store.js'
import { openOAuthWindow, resolveReturnPath, sendOAuthCallback, takeOAuthCallback, takePendingOAuth } from '@/utils/oauth.js'

const providers = [
  { id: 'gitcode', name: 'GitCode', icon: CodeOutlined },
  { id: 'github', name: 'GitHub', icon: GithubOutlined },
  { id: 'agentos', name: 'AgentOS', icon: ApiOutlined }
]
const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const site = useSiteConfigStore()
const visibleProviders = computed(() => site.config
  ? providers.filter(({ id }) => site.config[id + '_oauth_enabled'] === true)
  : providers)
const isCompleting = ref(false)
const authorizingProvider = ref('')
const isCallbackSent = ref(false)
const loginError = ref('')
const loginNotice = ref('')
const providerName = computed(() => providers.find(({ id }) => id === authorizingProvider.value)?.name)
const AUTHORIZATION_TIMEOUT = 10 * 60 * 1000
let authorizationWindow
let windowCheck
let authorizationTimeout

// 本地开发可回跳到当前回环 IP 与端口，线上使用后端配置的登录页。
function getDevRedirectTo() {
  const host = window.location.hostname
  if (!import.meta.env.DEV || window.location.protocol !== 'http:' || !['127.0.0.1', '[::1]'].includes(host)) return undefined
  return new URL(router.resolve({ name: 'login' }).href, window.location.origin).href
}

// 释放通道和检测任务，关闭仍可控制的授权窗口。
function closeAuthorization() {
  window.clearInterval(windowCheck)
  window.clearTimeout(authorizationTimeout)
  authorizationWindow?.close()
  authorizationWindow = undefined
  authorizingProvider.value = ''
}

// 主动结束等待后可立即重试。
function handleCancel() {
  closeAuthorization()
  loginNotice.value = '已取消等待，可以重新选择登录方式。'
}

/** 在新窗口发起授权，保留原页面和本次授权来源。 */
function handleAuthorize(provider) {
  if (authorizingProvider.value || isCompleting.value) return
  closeAuthorization()
  loginError.value = ''
  loginNotice.value = ''

  try {
    const url = http.AuthAPI.getOAuthAuthorizeUrl({ provider, redirectTo: getDevRedirectTo() })
    const returnPath = resolveReturnPath(router, route.query.redirect)
    const attempt = openOAuthWindow(url, (callback) => {
      if (authorizationWindow !== attempt) return
      closeAuthorization()
      handleCallback(callback, { provider, returnPath })
    })
    authorizationWindow = attempt
    authorizingProvider.value = provider
    windowCheck = window.setInterval(() => {
      const startError = attempt.getStartError()
      if (startError) {
        closeAuthorization()
        loginError.value = startError
      } else if (attempt.closed && document.hasFocus()) {
        // 厂商页面隔离时窗口也可能显示 closed，恢复按钮并允许同一次授权回传。
        window.clearInterval(windowCheck)
        authorizingProvider.value = ''
        loginNotice.value = '可以重新选择登录方式。'
      }
    }, 400)
    authorizationTimeout = window.setTimeout(() => {
      closeAuthorization()
      loginNotice.value = '授权等待超时，请重新登录。'
    }, AUTHORIZATION_TIMEOUT)
  } catch (error) {
    closeAuthorization()
    loginError.value = error.message || '暂时无法发起授权，请重试。'
  }
}

/** 原窗口收到一次性会话后完成兑换，并继续登录前的业务操作。 */
async function handleCallback(callback, pending) {
  isCompleting.value = true
  loginNotice.value = ''
  let exchangedToken = ''
  try {
    if (callback.error || callback.status || callback.errorCode) {
      loginError.value = callback.error || '授权未完成，请重新登录。'
      return
    }
    if (!callback.session || pending?.provider !== callback.provider || !providers.some(({ id }) => id === callback.provider)) {
      loginError.value = '授权会话无效，请在当前页面重新发起登录。'
      return
    }

    const result = await http.AuthAPI.exchangeOAuthSession({
      provider: callback.provider,
      session: callback.session
    }, { silentError: true, timeout: 15000 })

    exchangedToken = typeof result?.access_token === 'string' ? result.access_token.trim() : ''
    if (!exchangedToken) throw new Error('登录服务未返回访问令牌')
    auth.setToken(exchangedToken)
    if (!await auth.restoreUser()) throw new Error('无法验证当前用户，请重新登录。')
    await router.replace(resolveReturnPath(router, pending.returnPath))
  } catch (error) {
    if (exchangedToken && auth.token === exchangedToken) auth.clearSession()
    loginError.value = error.message || '暂时无法完成授权，请重新登录。'
  } finally {
    isCompleting.value = false
  }
}

/** 回跳窗口只转发授权结果，已有的同页授权则继续原流程。 */
function handleLoginReturn(callback) {
  try {
    const pending = takePendingOAuth()
    if (pending?.channelName) {
      sendOAuthCallback(pending.channelName, callback)
      isCallbackSent.value = true
      window.close()
      return
    }
    handleCallback(callback, pending)
  } catch (error) {
    loginError.value = error.message || '无法返回授权结果，请重新登录。'
  }
}

// 访客从总览进入，清除当前标签页中的账号会话。
function handleGuest() {
  closeAuthorization()
  auth.clearSession()
  router.replace({ name: 'dashboard' })
}

onMounted(() => {
  site.load().catch(() => {})
  window.addEventListener('pagehide', closeAuthorization)
  const callback = takeOAuthCallback()
  if (callback) {
    handleLoginReturn(callback)
  } else if (import.meta.env.DEV && window.location.protocol === 'http:' && window.location.hostname === 'localhost') {
    // 回调只接受字面回环 IP，授权前统一站点来源以保留当前标签页状态。
    const login = new URL(window.location.href)
    login.hostname = '127.0.0.1'
    window.location.replace(login)
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('pagehide', closeAuthorization)
  closeAuthorization()
})
</script>

<style scoped lang="less">
.login-page {
  display: grid;
  grid-template-columns: minmax(0, 1.05fr) minmax(0, 1fr);
  min-height: 100vh;
  color: #18223c;
  background: #fffefa;
}

.login-hero {
  padding: clamp(32px, 5vw, 80px);
  background:
    linear-gradient(180deg, rgb(247 248 255 / 38%), transparent 60%),
    #ebeffa url('@/assets/images/login-skill-network.png') center 58% / cover no-repeat;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-mark {
  display: grid;
  flex: 0 0 auto;
  width: 40px;
  height: 40px;
  place-items: center;
  border-radius: 12px;
  color: #fff;
  background: #5146a6;
  font-size: 20px;
}

.brand-name {
  display: block;
  font-size: 23px;
  font-weight: 700;
  letter-spacing: -0.03em;
  line-height: 24px;
}

.brand-description {
  margin: 0;
  color: #465473;
  font-size: 14px;
  line-height: 18px;
}

.login-panel {
  display: grid;
  align-items: center;
  justify-items: center;
  padding: 48px clamp(28px, 6vw, 96px);
}

.login-content {
  width: min(100%, 420px);
}

.login-header {
  margin-bottom: 36px;

  h1 {
    margin: 0;
    font-size: clamp(31px, 3vw, 44px);
    font-weight: 720;
    line-height: 1.15;
    letter-spacing: -0.045em;
  }

  p {
    margin: 14px 0 0;
    color: #52617b;
    font-size: 16px;
    line-height: 1.6;
  }
}

.login-alert {
  margin-bottom: 20px;
}

.provider-list {
  display: grid;
  gap: 12px;
}

.provider-button.ant-btn {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-content: flex-start;
  height: 62px;
  padding: 0 16px;
  border: 1px solid #dedfed;
  border-radius: 14px;
  background: #fff;
  box-shadow: 0 2px 3px rgb(46 38 89 / 4%);
  color: #202a43;
  font-size: 15px;
  font-weight: 650;
  text-align: left;

  &:not(:disabled):hover {
    border-color: #8376cb;
    background: #f8f6ff;
    color: #3b2d87;
  }

  &:focus-visible {
    outline: 2px solid #5a49b1;
    outline-offset: 3px;
  }

  &:disabled {
    opacity: 0.6;
  }
}

.provider-icon {
  display: inline-grid;
  flex: 0 0 auto;
  width: 34px;
  height: 34px;
  place-items: center;
  border-radius: 9px;
  font-size: 17px;
}

.provider-icon--gitcode {
  background: #fcecee;
  color: #a93242;
}

.provider-icon--github {
  background: #eef0f4;
  color: #242a35;
}

.provider-icon--agentos {
  background: #eeeafa;
  color: #5241a1;
}

.provider-label {
  flex: 1;
}

.provider-arrow {
  margin-left: auto;
  color: #5d6480;
  font-size: 14px;
}

.guest-footer {
  display: flex;
  justify-content: center;
  margin-top: 22px;
  padding-top: 16px;
  border-top: 1px solid #ece9f1;
}

.guest-browse.ant-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  height: 36px;
  padding-inline: 15px;
  border-radius: 18px;
  background: #f4f1fa;
  color: #594882;
  font-weight: 550;

  &:not(:disabled):hover {
    background: #eae4f6;
    color: #423171;
  }

  &:focus-visible {
    outline: 2px solid #5a49b1;
    outline-offset: 3px;
  }
}

.callback-status {
  display: flex;
  align-items: center;
  gap: 12px;
  min-height: 62px;
  color: #465473;
}

</style>
