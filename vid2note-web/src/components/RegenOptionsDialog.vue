<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { RegenTarget, SummaryTemplateVO } from '@/api/types'
import {
  buildRegenTargets,
  defaultRegenAssociations,
  regenAssociationOptions,
  regenIncludesSummary,
  toggleRegenAssociation,
  type RegenAssociations,
  type RegenDialogTarget,
} from '@/utils/regenOptions'

/**
 * 重构确认面板（播放器 / 工作台 / 合集共用）：
 * 显示确认文案与可选关联勾选（默认全部不关联），字幕→可关联总结/导图（互不依赖，#107 导图由文稿生成），总结→可关联导图，导图无关联；
 * 当本次会生成总结时显示总结模板选择（播放器传入 templates/templateId）。
 */
const props = withDefaults(
  defineProps<{
    modelValue: boolean
    target: RegenDialogTarget
    message: string
    templates?: SummaryTemplateVO[]
    templateId?: number | null
    /** 默认勾选「关联重构导图」（导图页签缺总结时改为先重构总结并关联导图） */
    presetLinkMindmap?: boolean
    title?: string
    confirmText?: string
  }>(),
  { templates: () => [], templateId: 0, presetLinkMindmap: false, title: '', confirmText: '' },
)
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'confirm', payload: { targets: RegenTarget[]; templateId?: number }): void
}>()

const linkSummary = ref(false)
const linkMindmap = ref(false)
const tplId = ref<number>(props.templateId ?? 0)

const associations = computed<RegenAssociations>(() => ({
  linkSummary: linkSummary.value,
  linkMindmap: linkMindmap.value,
}))
const optionList = computed(() => regenAssociationOptions(props.target))
const targets = computed(() => buildRegenTargets(props.target, associations.value))
const showTemplate = computed(() => regenIncludesSummary(props.target, associations.value))

function reset(): void {
  const d = defaultRegenAssociations()
  linkSummary.value = d.linkSummary
  linkMindmap.value = props.presetLinkMindmap ?? d.linkMindmap
  tplId.value = props.templateId ?? 0
}
watch(
  () => props.modelValue,
  (v) => {
    if (v) reset()
  },
)
watch(
  () => props.target,
  () => {
    if (props.modelValue) reset()
  },
)
watch(
  () => props.templateId,
  (v) => {
    if (props.modelValue) tplId.value = v ?? 0
  },
)
watch(
  () => props.presetLinkMindmap,
  (v) => {
    if (props.modelValue) linkMindmap.value = v ?? false
  },
)

function isChecked(key: keyof RegenAssociations): boolean {
  return key === 'linkSummary' ? linkSummary.value : linkMindmap.value
}
function onToggle(key: keyof RegenAssociations, value: boolean | string | number): void {
  const next = toggleRegenAssociation(props.target, associations.value, key, !!value)
  linkSummary.value = next.linkSummary
  linkMindmap.value = next.linkMindmap
}
function onConfirm(): void {
  emit('confirm', {
    targets: targets.value,
    templateId: showTemplate.value ? tplId.value : undefined,
  })
}
function onCancel(): void {
  emit('update:modelValue', false)
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="title || $t('ui.25a605ac')"
    width="480px"
    :persistent="false"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <div class="regen-ask-msg">{{ message }}</div>
    <div v-if="optionList.length" class="regen-assoc">
      <el-checkbox
        v-for="o in optionList"
        :key="o.key"
        :model-value="isChecked(o.key)"
        @change="(v: boolean | string | number) => onToggle(o.key, v)"
      >
        {{ o.label }}
      </el-checkbox>
    </div>
    <div v-if="showTemplate" class="regen-ask-template">
      <span class="regen-ask-label">{{ $t('ui.d516edf1') }}</span>
      <el-select v-model="tplId" style="flex: 1" :title="$t('ui.7b17c6ff')">
        <el-option :label="$t('ui.15aaacea')" :value="0" />
        <el-option :label="$t('ui.c02e8938')" :value="-1" />
        <el-option v-for="t in templates" :key="t.id" :label="t.name" :value="t.id" />
      </el-select>
    </div>
    <template #footer>
      <el-button @click="onCancel">{{ $t('ui.f2dd4d01') }}</el-button>
      <el-button type="primary" @click="onConfirm">{{ confirmText || $t('ui.e37d9ec4') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.regen-ask-msg {
  font-size: 13px;
  line-height: 1.7;
  color: var(--v2n-text);
}
.regen-assoc {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
  margin-top: 12px;
}
.regen-ask-template {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 14px;
}
.regen-ask-label {
  flex: none;
  font-size: 13px;
  color: var(--v2n-text-dim, var(--v2n-text));
}
</style>
