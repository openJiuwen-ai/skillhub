<template>
  <div class="metric-strip m-b-md">
    <component
      :is="selectable ? 'button' : 'div'" v-for="item in items" :key="item.key"
      :type="selectable ? 'button' : undefined" class="metric" :class="item.tone"
      :disabled="selectable && loading ? true : undefined"
      :aria-pressed="selectable ? active === item.key : undefined" @click="selectable && $emit('select', item.key)"
    >
      <span class="metric-icon"><component :is="item.icon" /></span>
      <span class="metric-text">
        <span>{{ item.label }}</span>
        <a-skeleton-input v-if="loading" size="small" active class="metric-skeleton" />
        <strong v-else>{{ item.value ?? '—' }}</strong>
        <small v-if="item.note && !loading">{{ item.note }}</small>
      </span>
    </component>
  </div>
</template>

<script setup>
defineProps({
  items: { type: Array, required: true },
  active: { type: String, default: '' },
  selectable: Boolean,
  loading: Boolean
})
defineEmits(['select'])
</script>

<style scoped lang="less">
.metric-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}

.metric {
  --ink: #285dd3;
  --wash: #ebf2ff;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  min-width: 0;
  padding: 18px;
  background: #fff;
  border: 1px solid #e2e8f3;
  border-radius: 14px;
  text-align: start;
  color: #50617a;

  &.green { --ink: #087b69; --wash: #e2f7f0; }
  &.orange { --ink: #b85d0b; --wash: #fff3e2; }
  &.red { --ink: #c3374b; --wash: #ffedf0; }
  &.violet { --ink: #6e51cd; --wash: #f0ecff; }
}

button.metric {
  cursor: pointer;
  transition: border-color .15s, background-color .15s;
  &:hover { border-color: var(--ink); }
  &[aria-pressed='true'] {
    background: linear-gradient(120deg, #fff 25%, var(--wash));
    border-color: var(--ink);
  }
}

.metric-icon {
  display: grid;
  place-items: center;
  flex: none;
  width: 36px;
  height: 36px;
  border-radius: 11px;
  background: var(--wash);
  color: var(--ink);
  font-size: 18px;
}

.metric-text {
  display: grid;
  gap: 3px;
  min-width: 0;
  strong { font-size: 26px; font-weight: 700; color: #152644; line-height: 1.3; font-variant-numeric: tabular-nums; }
  small { color: #65758d; font-size: 12px; }
}

.metric-skeleton {
  width: 46px;

  :deep(.ant-skeleton-input) {
    width: 100%;
    min-width: 0;
  }
}

@media (max-width: 1180px) {
  .metric-strip { gap: 10px; }
  .metric { padding: 14px 10px; gap: 8px; }
  .metric-icon { width: 30px; height: 30px; }
}
</style>
