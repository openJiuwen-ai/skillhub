<template>
  <a-flex class="pills" wrap="wrap" :gap="6" role="group" :aria-label="label">
    <button v-for="item in options" :key="item.value" type="button"
      :aria-pressed="item.value === value" @click="$emit('change', item.value)">
      {{ item.label }}<span v-if="item.count != null">{{ item.count }}</span>
    </button>
  </a-flex>
</template>

<script setup>
defineProps({
  options: { type: Array, required: true },
  value: { type: String, required: true },
  label: { type: String, required: true }
})
defineEmits(['change'])
</script>

<style scoped lang="less">
.pills button {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 5px 11px;
  border-radius: 8px;
  border: 1px solid transparent;
  color: #4c5e79;
  background: transparent;
  font: inherit;
  line-height: 20px;
  cursor: pointer;
  &:hover { background: #f4f7fc; }
  &[aria-pressed='true'] {
    background: #eaf1ff;
    color: #1d54cf;
    font-weight: 600;
    span { background: #fff; }
  }
  span {
    min-width: 18px;
    padding: 0 5px;
    background: #f1f4f9;
    border-radius: 9px;
    font-size: 12px;
    line-height: 18px;
    font-variant-numeric: tabular-nums;
  }
}
</style>
