<template>
  <div class="markdown-preview" v-html="html" />
</template>

<script setup>
defineProps({ html: { type: String, required: true } })
</script>

<style scoped lang="less">
.markdown-preview {
  color: #263550;
  line-height: 1.75;
  overflow-wrap: anywhere;

  :deep([id]) { scroll-margin-top: 88px; }
  :deep(> :first-child) { margin-top: 0; }

  :deep(h1), :deep(h2), :deep(h3), :deep(h4) { margin: 1em 0 .5em; color: #162440; font-weight: 650; }
  :deep(h1) { font-size: 1.65em; border-bottom: 1px solid #e8edf6; padding-bottom: .35em; }
  :deep(h2) { font-size: 1.35em; }
  :deep(h3) { font-size: 1.15em; }
  :deep(ul), :deep(ol) { padding-inline-start: 1.55em; }
  :deep(ul) { list-style: disc; }
  :deep(ol) { list-style: decimal; }
  :deep(blockquote) { padding: 4px 12px; border-inline-start: 3px solid #b9c9e9; color: #536680; background: #f6f8fc; }
  :deep(pre) { overflow: auto; padding: 10px 12px; border-radius: 8px; background: #f3f6fa; }
  :deep(:not(pre) > code) { padding: 2px 4px; border-radius: 4px; background: #f3f6fa; }
  :deep(table) { display: block; max-width: 100%; overflow-x: auto; border-collapse: collapse; }
  :deep(th), :deep(td) { padding: 5px 9px; border: 1px solid #e0e7f2; }
  :deep(th) { background: #f3f6fa; }
}
</style>
