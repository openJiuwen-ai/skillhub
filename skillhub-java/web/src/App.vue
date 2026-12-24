<template>
  <a-config-provider :locale="zhCN" :theme="theme">
    <a-app>
      <router-view v-slot="{ Component, route }">
        <component :is="Component" v-if="route.meta.standalone" />
        <WorkspaceShell v-else>
          <component :is="Component" />
        </WorkspaceShell>
      </router-view>
    </a-app>
  </a-config-provider>
</template>

<script setup>
import zhCN from 'ant-design-vue/es/locale/zh_CN'
import WorkspaceShell from '@/modules/skillhub/WorkspaceShell.vue'

const theme = {
  token: {
    colorPrimary: '#336cfb',
    borderRadius: 8
  }
}
</script>
