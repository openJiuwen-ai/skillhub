<template>
  <a-result :status="route.meta.status || 'info'" :title="route.meta.title" :sub-title="route.meta.description">
    <template #extra>
      <a-space>
        <PageBackButton :to="{ name: 'dashboard' }" label="返回总览" />
        <router-link v-if="route.name === 'denied'" :to="{ name: 'login' }">切换账号</router-link>
      </a-space>
    </template>
  </a-result>
</template>

<script setup>
import { useRoute } from 'vue-router'
import PageBackButton from './components/PageBackButton.vue'

const route = useRoute()
</script>
