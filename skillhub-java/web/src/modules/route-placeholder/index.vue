<template>
  <main class="flex min-h-screen items-center justify-center">
    <a-result status="error" :title="route.meta.title" sub-title="认证服务暂时不可用，请稍后重试。">
      <template #extra>
        <a-space>
          <a-button type="primary" @click="handleRetry">重试</a-button>
          <RouterLink :to="{ name: 'login', query: { redirect: route.query.redirect } }">重新登录</RouterLink>
        </a-space>
      </template>
    </a-result>
  </main>
</template>

<script setup>
import { RouterLink, useRoute, useRouter } from 'vue-router'
import { resolveReturnPath } from '@/utils/oauth.js'

const route = useRoute()
const router = useRouter()

// 重新进入原页面，交由路由守卫再次验证。
function handleRetry() {
  router.replace(resolveReturnPath(router, route.query.redirect))
}
</script>
