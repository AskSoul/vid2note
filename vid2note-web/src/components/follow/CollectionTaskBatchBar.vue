<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowDown, Collection, Download, FolderAdd, RefreshRight } from '@element-plus/icons-vue'
import { archiveTask, createCategory, deleteTask, retryTask, setTaskCategory } from '@/api/tasks'
import BatchDownloadDialog from '@/components/BatchDownloadDialog.vue'
import type { CategoryVO, TaskVO } from '@/api/types'

/** 合集详情任务卡批量管理条（对应频道页任务卡批量条：分类/归档/下载/删除） */
const props = defineProps<{
  tasks: TaskVO[]
  categories: CategoryVO[]
  selectedIds: number[]
  busy: boolean
  message: string
}>()

const emit = defineEmits<{
  (e: 'update:selectedIds', ids: number[]): void
  (e: 'update:busy', busy: boolean): void
  (e: 'update:message', msg: string): void
  (e: 'done'): void
  (e: 'exit'): void
  (e: 'manage-categories'): void
}>()

const selectedTasks = computed(() => props.tasks.filter((t) => props.selectedIds.includes(t.id)))
const allSelected = computed(() => props.tasks.length > 0 && props.selectedIds.length >= props.tasks.length)
const someSelected = computed(() => props.selectedIds.length > 0 && !allSelected.value)
const allArchived = computed(() => selectedTasks.value.length > 0 && selectedTasks.value.every((t) => t.archived))
const commonCat = computed<number | null | undefined>(() => {
  const ts = selectedTasks.value
  if (!ts.length) return undefined
  const first = ts[0].categoryId ?? null
  return ts.every((t) => (t.categoryId ?? null) === first) ? first : undefined
})
const failedTasks = computed(() => selectedTasks.value.filter((t) => t.status === 'FAILED'))
const dlVisible = ref(false)
const downloadTargets = computed(() =>
  selectedTasks.value.map((t) => ({ id: t.id, label: t.title || tr('follow.6482b4e9') })))

function toggleAll(v: boolean) {
  if (props.busy) return
  emit('update:selectedIds', v ? props.tasks.map((t) => t.id) : [])
}

async function pickCategoryId(cmd: string | number | object): Promise<number | null | undefined> {
  if (cmd === '__new') {
    try {
      const { value } = await ElMessageBox.prompt(tr('follow.0f0897b8'), tr('follow.76047f44'), {
        inputValidator: (v) => !!(v || '').trim() || tr('follow.8bdd2ed1'),
        confirmButtonText: tr('follow.1161481e'),
        cancelButtonText: tr('follow.be329399'),
      })
      const created = await createCategory(String(value || '').trim())
      return created.id
    } catch (e) {
      if (e === 'cancel' || e === 'close') return undefined
      throw e
    }
  }
  return cmd === -1 ? null : Number(cmd)
}

async function setBusy(on: boolean, msg = '') {
  emit('update:busy', on)
  emit('update:message', msg)
}

async function onBatchCategory(cmd: string | number | object) {
  if (props.busy || !selectedTasks.value.length) return
  let target: number | null | undefined
  try {
    target = await pickCategoryId(cmd)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.ba9a8948'))
    return
  }
  if (target === undefined) return
  await setBusy(true, tr('follow.d34ec770'))
  let ok = 0
  let fail = 0
  for (const t of selectedTasks.value) {
    try {
      await setTaskCategory(t.id, target)
      ok++
    } catch {
      fail++
    }
  }
  await setBusy(false)
  if (fail === 0) ElMessage.success(tr('follow.bb35d528', [ok]))
  else ElMessage.warning(tr('follow.381a24fc', [ok, fail]))
  emit('done')
}

async function onBatchRetry() {
  if (props.busy || !failedTasks.value.length) return
  await setBusy(true, tr('follow.076c6891'))
  let ok = 0
  let fail = 0
  for (const t of failedTasks.value) {
    try {
      await retryTask(t.id)
      ok++
    } catch {
      fail++
    }
  }
  await setBusy(false)
  if (fail === 0) ElMessage.success(tr('follow.723f12bb', [ok]))
  else ElMessage.warning(tr('follow.79e0fe46', [ok, fail]))
  emit('update:selectedIds', [])
  emit('done')
  emit('exit')
}

async function onBatchArchive() {
  if (props.busy || !selectedTasks.value.length) return
  const target = !allArchived.value
  await setBusy(true, target ? tr('follow.93a28ca8') : tr('follow.448f525c'))
  let ok = 0
  let fail = 0
  for (const t of selectedTasks.value) {
    try {
      await archiveTask(t.id, target)
      ok++
    } catch {
      fail++
    }
  }
  await setBusy(false)
  if (fail === 0) ElMessage.success(target ? tr('follow.d6944e7e', [ok]) : tr('follow.4a0a217a', [ok]))
  else ElMessage.warning(tr('follow.ad8db48f', [target ? tr('follow.61f51713') : tr('follow.a2a1c684'), ok, fail]))
  emit('update:selectedIds', [])
  emit('done')
}

async function onBatchDelete() {
  if (props.busy || !selectedTasks.value.length) return
  try {
    await ElMessageBox.confirm(
      tr('follow.d31bc354', [selectedTasks.value.length]),
      tr('follow.deb38e12'), { type: 'warning', confirmButtonText: tr('follow.45ade9eb'), cancelButtonText: tr('follow.be329399') },
    )
  } catch {
    return
  }
  await setBusy(true, tr('follow.a2f4410d'))
  let ok = 0
  let fail = 0
  for (const t of selectedTasks.value) {
    try {
      await deleteTask(t.id)
      ok++
    } catch {
      fail++
    }
  }
  await setBusy(false)
  if (fail === 0) ElMessage.success(tr('follow.4dcf1630', [ok]))
  else ElMessage.warning(tr('follow.20a72aa6', [ok, fail]))
  emit('update:selectedIds', [])
  emit('done')
}
</script>

<template>
  <div class="batch-bar">
    <div class="batch-head">
      <el-checkbox
        style="margin-right: 0"
        :model-value="allSelected"
        :indeterminate="someSelected"
        :disabled="busy"
        @change="toggleAll"
      >{{ $t('follow.631f4dbc') }}</el-checkbox>
      <span class="batch-count">
        <template v-if="busy">{{ message || $t('follow.143390c5') }}</template>
        <template v-else>{{ $t('follow.f5bf1729') }} {{ selectedIds.length }} {{ $t('follow.305e0af3') }}</template>
      </span>
    </div>
    <div class="batch-actions">
      <el-dropdown trigger="click" :persistent="false" :disabled="!selectedTasks.length || busy" @command="onBatchCategory">
        <el-button size="small" :disabled="!selectedTasks.length || busy">
          <el-icon style="margin-right: 2px"><Collection /></el-icon>{{ $t('follow.b5e5783b') }}
          <el-icon style="margin-left: 2px"><ArrowDown /></el-icon>
        </el-button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item :command="-1" :class="{ 'is-active-cat': commonCat === null }">{{ $t('follow.5add9656') }}</el-dropdown-item>
            <el-dropdown-item
              v-for="c in categories"
              :key="c.id"
              :command="c.id"
              :class="{ 'is-active-cat': commonCat === c.id }"
              divided
            >{{ c.name }}</el-dropdown-item>
            <el-dropdown-item command="__new" divided :icon="FolderAdd">{{ $t('follow.be4d5c28') }}</el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>
      <el-button
        size="small"
        type="primary"
        plain
        :icon="RefreshRight"
        :disabled="!failedTasks.length || busy"
        @click="onBatchRetry"
      >{{ $t('follow.e612a97c') }}{{ failedTasks.length ? `（${failedTasks.length}）` : '' }}</el-button>
      <el-button size="small" :disabled="!selectedTasks.length || busy" @click="onBatchArchive">
        {{ allArchived ? $t('follow.a2a1c684') : $t('follow.61f51713') }}
      </el-button>
      <el-button size="small" :disabled="!selectedTasks.length || busy" @click="dlVisible = true">
        <el-icon style="margin-right: 2px"><Download /></el-icon>{{ $t('follow.04632036') }}
      </el-button>
      <el-button size="small" type="danger" plain :disabled="!selectedTasks.length || busy" @click="onBatchDelete">{{ $t('follow.45ade9eb') }}</el-button>
      <el-button size="small" text :disabled="busy" @click="emit('exit')">{{ $t('follow.4cab8ff4') }}</el-button>
    </div>
    <BatchDownloadDialog v-model="dlVisible" :tasks="downloadTargets" :root-group="0" />
  </div>
</template>
