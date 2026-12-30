<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import { listGroups } from '@/api/tasks'
import type { UnsubscribeGroupMode, UnsubscribeTaskAction } from '@/api/follow'
import { clipUnsubGroupName, nextUnsubGroupName } from '@/utils/follow'

/** 取消订阅确认弹窗（2026-12-26）：有已生成任务时让用户明确选择移入工作台分组或同时删除 */
const props = defineProps<{
  modelValue: boolean
  kind: 'channel' | 'collection'
  displayName: string
  generatedTaskCount: number
  busy?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'confirm', payload: { action: UnsubscribeTaskAction; groupMode: UnsubscribeGroupMode }): void
}>()

const action = ref<UnsubscribeTaskAction>('none')
const groupMode = ref<UnsubscribeGroupMode>('merge')
const hasSameNameGroup = ref(false)

const kindLabel = computed(() => (props.kind === 'collection' ? tr('follow.c1e3f205') : tr('follow.79eed81d')))
const titleName = computed(() => props.displayName.trim() || kindLabel.value)
const groupName = computed(() => clipUnsubGroupName(titleName.value))
const nextGroupName = computed(() => nextUnsubGroupName(titleName.value, 2))
const hasTasks = computed(() => props.generatedTaskCount > 0)

function close() {
  if (props.busy) return
  emit('update:modelValue', false)
}

async function loadSameNameGroup() {
  hasSameNameGroup.value = false
  try {
    const groups = await listGroups()
    if (!props.modelValue) return
    hasSameNameGroup.value = (groups || []).some((g) => g.name === groupName.value)
  } catch {
    /* 拉取失败按无同名处理，后端仍会校验合并/新建 */
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return
    action.value = hasTasks.value ? 'move' : 'none'
    groupMode.value = 'merge'
    hasSameNameGroup.value = false
    if (hasTasks.value) void loadSameNameGroup()
  },
  { immediate: true },
)

async function onConfirm() {
  if (props.busy) return
  const act: UnsubscribeTaskAction = hasTasks.value ? action.value : 'none'
  if (act === 'delete') {
    try {
      await ElMessageBox.confirm(
        tr('follow.0b06ab05', [props.generatedTaskCount]),
        tr('follow.8dbe1378'),
        { type: 'warning', confirmButtonText: tr('follow.57a02f56'), cancelButtonText: tr('follow.be329399') },
      )
    } catch {
      return
    }
  }
  emit('confirm', { action: act, groupMode: groupMode.value })
}
</script>

<template>
  <el-dialog
    :model-value="modelValue"
    :title="$t('follow.640d3095')"
    width="520px"
    append-to-body
    :close-on-click-modal="!busy"
    class="unsub-dialog"
    @update:model-value="(v: boolean) => emit('update:modelValue', v)"
  >
    <div class="unsub-body">
      <div class="unsub-lead">{{ $t('follow.f8fb444e') }}{{ kindLabel }}{{ $t('common.punct.lquote') }}{{ titleName }}{{ $t('common.punct.rquoteQ') }}</div>
      <div class="unsub-sub">{{ $t('follow.744c3ca8') }}</div>

      <template v-if="hasTasks">
        <div class="unsub-count">{{ $t('follow.dd5f0f96') }} {{ generatedTaskCount }} {{ $t('follow.72114cf5') }}</div>
        <el-radio-group v-model="action" class="unsub-actions">
          <div class="unsub-opt unsub-opt-move" :class="{ active: action === 'move' }" @click="action = 'move'">
            <el-radio v-model="action" value="move" @click.stop />
            <div class="unsub-opt-text">
              <div class="unsub-opt-title">{{ $t('follow.f16b50d3') }}{{ groupName }}{{ $t('common.punct.rquote') }}</div>
              <div class="unsub-opt-desc">{{ $t('follow.a3981371') }}</div>
            </div>
          </div>
          <div v-if="action === 'move' && hasSameNameGroup" class="unsub-group-mode">
            <div class="unsub-group-tip">{{ $t('follow.fdd360c8') }}{{ groupName }}{{ $t('common.punct.rquoteColon') }}</div>
            <el-radio-group v-model="groupMode" class="unsub-group-options">
              <el-radio value="merge" class="unsub-merge">{{ $t('follow.e2f13e48') }}</el-radio>
              <el-radio value="new" class="unsub-new">{{ $t('follow.3c0a8e24') }}{{ nextGroupName }}{{ $t('common.punct.rquote') }}</el-radio>
            </el-radio-group>
          </div>
          <div class="unsub-opt unsub-opt-delete" :class="{ active: action === 'delete' }" @click="action = 'delete'">
            <el-radio v-model="action" value="delete" @click.stop />
            <div class="unsub-opt-text">
              <div class="unsub-opt-title">{{ $t('follow.7b714747') }} {{ generatedTaskCount }} {{ $t('follow.fc4b0d86') }}</div>
              <div class="unsub-opt-desc warn">{{ $t('follow.eef225bd') }}</div>
            </div>
          </div>
        </el-radio-group>
        <div class="unsub-note">
          {{ $t('follow.f2605920') }}
        </div>
      </template>
      <div v-else class="unsub-none">{{ $t('follow.0ff03220') }}</div>
    </div>
    <template #footer>
      <el-button :disabled="busy" @click="close">{{ $t('follow.be329399') }}</el-button>
      <el-button type="danger" :loading="busy" @click="onConfirm">{{ $t('follow.8f3edb37') }}</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.unsub-body {
  font-size: 13px;
  color: var(--v2n-text, #333);
}
.unsub-lead {
  font-size: 14px;
  font-weight: 700;
  line-height: 1.6;
  word-break: break-word;
}
.unsub-sub {
  margin-top: 4px;
  color: var(--v2n-text-dim, #889);
  line-height: 1.6;
}
.unsub-count {
  margin: 14px 0 8px;
  font-weight: 600;
}
.unsub-actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 8px;
  width: 100%;
}
.unsub-opt {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid var(--v2n-border, #dfe3ea);
  border-radius: 10px;
  cursor: pointer;
  transition: border-color 0.15s, background 0.15s;
}
.unsub-opt.active {
  border-color: #f56c6c;
  background: rgba(245, 108, 108, 0.05);
}
.unsub-opt-text {
  min-width: 0;
  flex: 1;
}
.unsub-opt-title {
  font-weight: 600;
  line-height: 1.5;
  word-break: break-word;
}
.unsub-opt-desc {
  margin-top: 3px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--v2n-text-dim, #889);
}
.unsub-opt-desc.warn {
  color: #f56c6c;
}
.unsub-group-mode {
  padding: 4px 12px 4px 28px;
}
.unsub-group-tip {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
  margin-bottom: 4px;
}
.unsub-group-options {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}
.unsub-merge,
.unsub-new {
  height: auto;
  margin-right: 0;
  white-space: normal;
  word-break: break-word;
}
.unsub-note {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #889);
}
.unsub-none {
  margin-top: 12px;
  line-height: 1.6;
  color: var(--v2n-text-dim, #889);
}
</style>
