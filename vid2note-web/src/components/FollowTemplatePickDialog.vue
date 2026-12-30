<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, ref, watch } from 'vue'
import { listTemplates } from '@/api/templates'
import type { SummaryTemplateVO } from '@/api/types'

/**
 * 「生成前选总结模板」弹窗（2026-12-08 用户需求）。
 *
 * 使用场景：订阅→动态、创作者频道页→回填的历史视频，点「生成」时先让用户挑模板。
 * 由 设置→常规「生成时选择总结模板」开关控制是否弹（默认关=直接用标准总结）。
 *
 * 选项口径与工作台创建框的 TemplateSelect 保持一致（0=标准总结 / -1=灵活总结 / >0=自定义），
 * 但这里是**一次性选择**、不写 localStorage——批量生成场景下弹一次对整批生效，
 * 用户下次未必还想用同一个模板，静默记忆反而容易选错。
 */
const visible = defineModel<boolean>('visible', { default: false })

const props = defineProps<{
  /** 本次要生成的条数（>1 时文案提示「将用于这 N 条」） */
  count?: number
}>()

const emit = defineEmits<{
  (e: 'confirm', templateId: number): void
  /** 取消（显式声明，让调用方清理待执行动作，避免下次打开误执行旧目标） */
  (e: 'cancel'): void
}>()

const templates = ref<SummaryTemplateVO[]>([])
const selected = ref<number>(0)
const loading = ref(false)

/** 固定在上面的内置两项（与 TemplateSelect 同序：标准总结 → 灵活总结） */
const builtins = computed(() => [
  { id: 0, label: tr('follow.3de97587') },
  { id: -1, label: tr('follow.e7ba86ba') },
])
const customs = computed(() => templates.value.filter((t) => t.id > 0))

watch(visible, async (v) => {
  if (!v) return
  selected.value = 0 // 每次打开都回默认，避免上次的选择残留导致「以为选了别的」
  if (templates.value.length) return
  loading.value = true
  try {
    templates.value = await listTemplates()
  } catch {
    templates.value = []
  } finally {
    loading.value = false
  }
})

function onClose() {
  emit('cancel')
}

function confirm() {
  visible.value = false
  emit('confirm', selected.value)
}
</script>

<template>
  <el-dialog v-model="visible" :title="$t('follow.d8e8d4a6')" width="420px" append-to-body :persistent="false" @close="onClose">
    <div class="tpl-pick-body">
      <div class="tpl-pick-hint">
        {{ $t('follow.30873dae') }}<template v-if="(props.count || 0) > 1">{{ $t('common.punct.comma') }}<b>{{ $t('follow.f429b042') }} {{ props.count }} {{ $t('follow.6198af1b') }}</b></template>{{ $t('follow.d9d14031') }}
      </div>
      <el-radio-group v-model="selected" class="tpl-pick-group">
        <el-radio v-for="b in builtins" :key="b.id" :value="b.id" class="tpl-pick-item">
          {{ b.label }}
        </el-radio>
        <template v-if="customs.length">
          <div class="tpl-pick-sep" />
          <el-radio v-for="t in customs" :key="t.id" :value="t.id" class="tpl-pick-item">
            {{ t.name }}
          </el-radio>
        </template>
      </el-radio-group>
      <div v-if="loading" class="tpl-pick-loading">{{ $t('follow.df768c1f') }}</div>
    </div>
    <template #footer>
      <el-button @click="visible = false">{{ $t('follow.be329399') }}</el-button>
      <el-button type="primary" @click="confirm">{{ $t('follow.a328d9a7') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.tpl-pick-body {
  padding: 2px 0 6px;
}
.tpl-pick-hint {
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #889);
  margin-bottom: 12px;
}
.tpl-pick-hint b {
  color: var(--v2n-text, #333);
}
.tpl-pick-group {
  display: flex;
  flex-direction: column;
  gap: 2px;
  align-items: stretch;
  width: 100%;
}
/* EP radio 默认 inline-flex，逐项铺满一行更好点（手机端也不挤） */
.tpl-pick-item {
  display: flex;
  margin-right: 0;
  height: 34px;
}
.tpl-pick-sep {
  height: 1px;
  margin: 6px 0;
  background: var(--v2n-border, #e6e8ee);
}
.tpl-pick-loading {
  margin-top: 8px;
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
}
</style>