<template>
  <a-flex justify="space-between" align="center" :gap="16" wrap="wrap" class="m-b-lg">
    <a-flex vertical :gap="4" class="page-heading">
      <a-flex align="center" :gap="12" wrap="wrap">
        <template v-if="loading">
          <h1 class="sr-only">{{ title }}</h1>
          <a-skeleton-input active size="large" class="heading-skeleton" />
        </template>
        <h1 v-else class="text-[28px] font-[700] leading-tight">{{ title }}</h1>
        <PageBackButton v-if="showBack && backTarget" :to="backTarget" :label="backText" />
      </a-flex>
      <a-skeleton-input v-if="loading" active size="small" class="description-skeleton" />
      <p v-else-if="description" class="text-prompt">{{ description }}</p>
    </a-flex>
    <a-flex v-if="$slots.actions" align="center" wrap="wrap" gap="small">
      <slot name="actions" />
    </a-flex>
  </a-flex>
</template>

<script setup>
import { computed, inject } from 'vue'
import { parentBreadcrumbKey } from '../use-workspace.js'
import PageBackButton from './PageBackButton.vue'

const props = defineProps({
  title: { type: String, required: true },
  description: { type: String, default: '' },
  loading: Boolean,
  showBack: Boolean,
  backTo: { type: [String, Object], default: null },
  backLabel: { type: String, default: '' }
})

const parentBreadcrumb = inject(parentBreadcrumbKey, null)
const backTarget = computed(() => props.backTo || parentBreadcrumb?.value?.to)
const backText = computed(() => props.backLabel || '返回' + (parentBreadcrumb?.value?.title || ''))
</script>

<style scoped lang="less">
.page-heading {
  min-width: 0;
  align-items: flex-start;
  overflow-wrap: anywhere;

  h1, p {
    margin: 0;
  }
}
.heading-skeleton, .description-skeleton {
  :deep(.ant-skeleton-input) { width: 100%; min-width: 0; }
}
.heading-skeleton { width: 190px; }
.description-skeleton { width: 260px; max-width: 100%; }
</style>
