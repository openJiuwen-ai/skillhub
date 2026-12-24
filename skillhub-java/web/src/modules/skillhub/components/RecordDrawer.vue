<template>
  <a-drawer :open="Boolean(record)" :title="title" :width="480" :mask-closable="false" @close="closeDrawer">
    <a-form ref="formRef" layout="vertical" :model="form">
      <a-form-item
        v-for="field in fields"
        :key="field.key"
        :name="field.key"
        :label="field.label"
        :rules="field.required ? [{ required: true, message: '请填写' + field.label }] : []"
      >
        <a-select v-if="field.type === 'select'" v-model:value="form[field.key]" :options="field.options" />
        <a-switch v-else-if="field.type === 'switch'" v-model:checked="form[field.key]" />
        <a-textarea v-else-if="field.type === 'textarea'" v-model:value="form[field.key]" :rows="3" />
        <a-input-number v-else-if="field.type === 'number'" v-model:value="form[field.key]" :min="field.min" :max="field.max" class="w-full" />
        <a-input v-else v-model:value="form[field.key]" :disabled="field.disabled" />
      </a-form-item>
    </a-form>
    <template #footer>
      <a-space>
        <a-button @click="closeDrawer">取消</a-button>
        <a-button type="primary" :loading="saving" @click="submit(false)">保存</a-button>
        <a-button v-if="allowNext && record?.id" :disabled="saving" @click="submit(true)">保存并编辑下一条</a-button>
      </a-space>
    </template>
  </a-drawer>
</template>

<script setup>
import { ref, watch } from 'vue'
import { confirmDiscard } from '../use-workspace.js'

const props = defineProps({
  record: { type: Object, default: null },
  title: { type: String, required: true },
  fields: { type: Array, required: true },
  saving: Boolean,
  allowNext: Boolean
})
const emit = defineEmits(['close', 'save'])
const form = ref({})
const formRef = ref(null)
let original = '{}'

watch(() => props.record, (record) => {
  form.value = Object.fromEntries(props.fields.map(({ key, initial }) => [key, record?.[key] ?? initial ?? '']))
  original = JSON.stringify(form.value)
  formRef.value?.clearValidate()
}, { immediate: true })

async function closeDrawer() {
  if (props.saving) return
  if (original === JSON.stringify(form.value) || await confirmDiscard()) emit('close')
}

async function submit(next) {
  try {
    await formRef.value?.validate()
    emit('save', { ...form.value }, next)
  } catch {
    // 表单字段会显示校验错误。
  }
}
</script>
