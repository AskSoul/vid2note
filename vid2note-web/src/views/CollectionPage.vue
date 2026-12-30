<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'; import { t as tr } from '@/i18n'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Check, Grid, List, Operation, Postcard, Search, VideoPlay } from '@element-plus/icons-vue'
import WorkbenchTopbar from '@/components/WorkbenchTopbar.vue'
import TaskCard from '@/components/workbench/TaskCard.vue'
import FollowTemplatePickDialog from '@/components/FollowTemplatePickDialog.vue'
import CollectionCategoryDialog from '@/components/follow/CollectionCategoryDialog.vue'
import CollectionTaskBatchBar from '@/components/follow/CollectionTaskBatchBar.vue'
import { buildCardMenuBundle, buildEntryMenuItems, entryStateLabel, sortTasksByCardTime, type CardRegenTarget } from '@/components/follow/collectionMenus'
import ContextMenu from '@/components/ContextMenu.vue'
import RegenOptionsDialog from '@/components/RegenOptionsDialog.vue'
import type { ContextMenuItem } from '@/components/contextMenuTypes'
import { canOpenTask } from '@/utils/taskQuickActions'
import { copyTaskSummary, continueTask as continueTaskRequest } from '@/composables/useTaskQuickActions'
import { useTaskRegenDialog } from '@/composables/useTaskRegenDialog'
import { PROCESSING_STATUSES, type CategoryVO, type TaskVO } from '@/api/types'
import type { CardItem } from '@/composables/workbenchTypes'
import { useAuthStore } from '@/stores/auth'
import { uiPrefs } from '@/stores/uiPrefs'
import { isTouch } from '@/composables/useDevice'
import { useFollowTemplatePick } from '@/composables/useFollowTemplatePick'
import { useCollectionViewed } from '@/components/follow/useCollectionViewed'
import { coverDirect, onCoverError } from '@/api/follow'
import { PLATFORM_LABEL, fmtDur, fmtTime } from '@/utils/follow'
import { fuzzyScore } from '@/utils/fuzzy'
import { readBack, withBack } from '@/utils/nav'
import { loadCollectionSnapshot, saveCollectionSnapshot } from '@/composables/wbSession'
import { archiveTask, createCategory, deleteTask, listCategories, retryTask, setTaskCategory } from '@/api/tasks'
import {
  createTaskFromCollectionVideo,
  getCollection,
  listCollectionEntries,
  listCollectionTasks,
  setCollectionVideoState,
  type CollectionEntry,
  type CollectionSubscription,
} from '@/api/followCollections'

/**
 * 合集详情页（2026-12-26）：参考频道创作者视频页的全页布局（顶栏 + 任务卡网格 + 下方条目列表/批量管理），
 * 不再用弹窗。上方网格=本合集已生成的任务（TaskCard 复用工作台三视图），下方=合集条目（点「生成」才建任务）。
 */
const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const collectionId = computed(() => Number(route.params.id || 0))

const sub = ref<CollectionSubscription | null>(null)
const tasks = ref<TaskVO[]>([])
const entries = ref<CollectionEntry[]>([])
const entriesLoaded = ref(false)
const categories = ref<CategoryVO[]>([])
const loading = ref(true)
const loaded = ref(false)
const loadError = ref('')

const initialSnap = loadCollectionSnapshot(collectionId.value)
const statusFilter = ref(
  typeof initialSnap.status === 'string' && ['ALL', 'PROCESSING', 'DONE', 'FAILED'].includes(initialSnap.status)
    ? initialSnap.status : 'ALL',
)
const catFilter = ref<'all' | 'none' | number>((() => {
  const c = initialSnap.cat
  if (c === 'none') return 'none'
  if (typeof c === 'string' && c !== '' && Number.isFinite(Number(c))) return Number(c)
  return 'all'
})())
const searchQuery = ref(typeof initialSnap.q === 'string' ? initialSnap.q : '')
let lastScrollY = typeof initialSnap.scrollY === 'number' ? initialSnap.scrollY : 0
const pageScrollEl = ref<HTMLElement | null>(null)
const coverFailed = reactive<Record<number, boolean>>({})
const entryCoverFailed = reactive(new Set<number>())
const creatingIds = reactive(new Set<number>())

const batchMode = ref(false)
const batchKeys = ref<number[]>([])
const batchBusy = ref(false)
const batchMsg = ref('')

const entryMenu = reactive({ visible: false, x: 0, y: 0, entry: null as CollectionEntry | null })
const cardMenu = reactive({ visible: false, x: 0, y: 0, task: null as TaskVO | null })
const {
  blankMenu,
  blankMenuItems,
  onPageContextMenu,
  applyEntryState,
  recordSeen,
  flushSeen,
} = useCollectionViewed({
  collectionId: () => collectionId.value,
  entries,
  entriesLoaded,
  reload: () => loadAll(true),
})
const taskBatchMode = ref(false)
const taskBatchKeys = ref<number[]>([])
const taskBatchBusy = ref(false)
const taskBatchMsg = ref('')
const catDialogVisible = ref(false)

const { tplPickVisible, askTemplateThen, onTplPickConfirm, onTplPickCancel } = useFollowTemplatePick()

const platformLabel = computed(() => {
  const p = sub.value?.platform || ''
  return p ? (PLATFORM_LABEL[p] || p) : ''
})
const accountName = computed(() => auth.user?.nickname || auth.user?.accountId || auth.user?.email || '')
const view = computed(() => uiPrefs.workbenchView)
const taskViewMode = computed<'list' | 'card' | 'gallery'>(() =>
  view.value === 'list' ? 'list' : view.value === 'gallery' ? 'gallery' : 'card')
const gridClasses = computed(() => ({
  'grid-compact': uiPrefs.compact,
  'is-list': view.value === 'list',
  'is-gallery': view.value === 'gallery',
}))
const searching = computed(() => searchQuery.value.trim().length > 0)
const statusFilters = computed(() => [
  { key: 'ALL', label: tr('follow.5b46bf85') },
  { key: 'PROCESSING', label: tr('follow.df547511') },
  { key: 'DONE', label: tr('follow.9f0e4645') },
  { key: 'FAILED', label: tr('follow.945505a2') },
])

const taskIdSet = computed(() => new Set(tasks.value.map((t) => t.id)))
const visibleEntries = computed(() =>
  entries.value.filter((e) => !(e.state === 'queued' && e.taskId != null && taskIdSet.value.has(e.taskId))))
const filteredTasks = computed(() => {
  let list = tasks.value
  if (statusFilter.value === 'PROCESSING') list = list.filter((t) => PROCESSING_STATUSES.includes(t.status))
  else if (statusFilter.value !== 'ALL') list = list.filter((t) => t.status === statusFilter.value)
  if (catFilter.value === 'none') list = list.filter((t) => t.categoryId == null)
  else if (catFilter.value !== 'all') list = list.filter((t) => t.categoryId === catFilter.value)
  const q = searchQuery.value.trim()
  if (q) list = list.filter((t) => fuzzyScore(`${t.title || ''} ${t.sourceUrl || ''}`, q) > 0)
  return list
})
const sortedTasks = computed(() => sortTasksByCardTime(filteredTasks.value, uiPrefs.cardTimeModeFollow))
const taskItems = computed<CardItem[]>(() =>
  sortedTasks.value.map((t) => ({
    key: `t${t.id}`,
    type: 'task',
    id: t.id,
    boardOrder: t.boardOrder,
    label: t.title || tr('follow.6482b4e9'),
    task: t,
  })))
const countText = computed(() => (searching.value
  ? tr('follow.c1dd6878', [filteredTasks.value.length])
  : tr('follow.72439d43', [filteredTasks.value.length])))
const anyProcessing = computed(() => tasks.value.some((t) => PROCESSING_STATUSES.includes(t.status)))
const batchAllSelected = computed(() =>
  visibleEntries.value.length > 0 && batchKeys.value.length >= visibleEntries.value.length)
const batchSomeSelected = computed(() => batchKeys.value.length > 0 && !batchAllSelected.value)

let pollTimer: number | undefined

function stopPoll() {
  if (pollTimer !== undefined) {
    window.clearInterval(pollTimer)
    pollTimer = undefined
  }
}

function syncPoll(on: boolean) {
  if (on && pollTimer === undefined) {
    pollTimer = window.setInterval(async () => {
      if (!collectionId.value) return
      try {
        tasks.value = await listCollectionTasks(collectionId.value)
      } catch {
        /* 轮询失败不打扰页面，下次重试 */
      }
    }, 5000)
  } else if (!on) {
    stopPoll()
  }
}

watch(anyProcessing, (on) => syncPoll(on))

function onPageScroll() {
  const el = pageScrollEl.value
  if (el) lastScrollY = el.scrollTop
}

function persistSnapshot() {
  saveCollectionSnapshot(collectionId.value, {
    status: statusFilter.value !== 'ALL' ? statusFilter.value : undefined,
    cat: catFilter.value !== 'all' ? String(catFilter.value) : undefined,
    q: searchQuery.value.trim() || undefined,
    scrollY: lastScrollY > 0 ? lastScrollY : undefined,
  })
}

watch([statusFilter, catFilter, searchQuery], persistSnapshot)
onBeforeUnmount(() => {
  stopPoll()
  persistSnapshot()
  void flushSeen()
})

function goBack() {
  router.push(readBack(route.query) || '/following?tab=collections')
}

function onAccountCmd(c: string) {
  const back = route.fullPath
  if (c === 'notes') return router.push(withBack('/notes', back))
  if (c === 'vocab') return router.push(withBack('/vocab', back))
  return router.push(withBack('/settings?tab=general', back))
}

async function loadCategoriesSafe() {
  try {
    categories.value = await listCategories()
  } catch {
    categories.value = []
  }
}

async function loadAll(silent = false) {
  if (!collectionId.value) {
    loadError.value = tr('follow.436b64fa')
    loading.value = false
    entriesLoaded.value = false
    return
  }
  if (!silent) loading.value = true
  if (!silent) loadError.value = ''
  try {
    const [c, e, t] = await Promise.all([
      getCollection(collectionId.value),
      listCollectionEntries(collectionId.value, 500),
      listCollectionTasks(collectionId.value),
    ])
    sub.value = c
    entries.value = e
    tasks.value = t
    loaded.value = true
    loadError.value = ''
    entriesLoaded.value = true
    recordSeen()
    if (!silent) void loadCategoriesSafe()
  } catch (e) {
    entriesLoaded.value = false
    const msg = e instanceof Error ? e.message : tr('follow.e69da099')
    if (!loaded.value || !silent) loadError.value = msg
    else ElMessage.error(msg)
  } finally {
    loading.value = false
  }
}

function openTask(task: TaskVO) {
  router.push({ path: `/player/${task.id}`, query: { back: route.fullPath } })
}

function onTaskCardClick(ev: MouseEvent, task: TaskVO | undefined) {
  if (!task) return
  const t = ev.target as Element | null
  if (t?.closest('button, a, input, textarea, .el-dropdown, .el-checkbox')) return
  if (taskBatchMode.value) {
    toggleTaskBatchItem(task)
    return
  }
  // 只要字幕生成成功（hasCues）就能打开笔记；失败任务无字幕才走重试
  if (task.status === 'FAILED' && !canOpenTask(task)) {
    void onRetryTask(task.id)
    return
  }
  openTask(task)
}

function onCoverErrorTask(taskId: number) {
  coverFailed[taskId] = true
}

async function onRetryTask(id: number) {
  try {
    await retryTask(id)
    ElMessage.success(tr('follow.7fea3a69'))
    await loadAll(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.9930064b'))
  }
}

async function onArchiveTask(task: TaskVO) {
  try {
    await archiveTask(task.id, !task.archived)
    ElMessage.success(task.archived ? tr('follow.5e817fe8') : tr('follow.f27d7b77'))
    await loadAll(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

async function onDeleteTask(task: TaskVO) {
  try {
    await ElMessageBox.confirm(tr('follow.6aa6ba44', [task.title || tr('follow.c8895e70')]), tr('follow.1039f241'), {
      type: 'warning',
      confirmButtonText: tr('follow.45ade9eb'),
      cancelButtonText: tr('follow.be329399'),
    })
  } catch {
    return
  }
  try {
    await deleteTask(task.id)
    ElMessage.success(tr('follow.f287802a'))
    await loadAll(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.ae803e9f'))
  }
}

async function onCategoryCommand(task: TaskVO | undefined, cmd: unknown) {
  if (!task) return
  try {
    let cid: number | null
    if (cmd === '__new') {
      const { value } = await ElMessageBox.prompt(tr('follow.0f0897b8'), tr('follow.76047f44'), {
        inputValidator: (v) => !!(v || '').trim() || tr('follow.8bdd2ed1'),
      })
      const created = await createCategory(String(value || '').trim())
      categories.value.push(created)
      cid = created.id
    } else {
      cid = cmd === -1 ? null : Number(cmd)
    }
    await setTaskCategory(task.id, cid)
    await loadAll(true)
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(e instanceof Error ? e.message : tr('follow.37f08850'))
  }
}

function doGenerateEntry(e: CollectionEntry) {
  if (creatingIds.has(e.id)) return
  askTemplateThen(async (templateId) => {
    creatingIds.add(e.id)
    try {
      const taskId = await createTaskFromCollectionVideo(e.id, templateId)
      ElMessage.success(tr('follow.74806c4b', [taskId]))
      await loadAll(true)
    } catch (err) {
      ElMessage.error(err instanceof Error ? err.message : tr('follow.97729b55'))
    } finally {
      creatingIds.delete(e.id)
    }
  })
}

function entryCover(e: CollectionEntry) {
  return { platform: sub.value?.platform || '', cover: e.cover }
}

function onEntryCoverError(ev: Event, e: CollectionEntry) {
  if (!onCoverError(ev, entryCover(e))) entryCoverFailed.add(e.id)
}

function toggleBatchEntry(e: CollectionEntry) {
  if (batchBusy.value) return
  const i = batchKeys.value.indexOf(e.id)
  if (i >= 0) batchKeys.value.splice(i, 1)
  else batchKeys.value.push(e.id)
}

function onEntryRowClick(ev: MouseEvent, e: CollectionEntry) {
  if (!batchMode.value || batchBusy.value) return
  const t = ev.target as HTMLElement | null
  if (t?.closest('a, button')) return
  toggleBatchEntry(e)
}

function toggleBatchAll(v: boolean) {
  if (batchBusy.value) return
  batchKeys.value = v ? visibleEntries.value.map((e) => e.id) : []
}

function enterBatch(preselect?: CollectionEntry) {
  closeEntryMenu()
  batchMode.value = true
  batchKeys.value = preselect ? [preselect.id] : []
  batchMsg.value = ''
}

function exitBatch() {
  batchMode.value = false
  batchKeys.value = []
  batchMsg.value = ''
}

function batchGenerate() {
  if (batchBusy.value || !batchKeys.value.length) return
  const count = batchKeys.value.length
  askTemplateThen(async (templateId) => {
    if (batchBusy.value) return
    batchBusy.value = true
    const ids = new Set(batchKeys.value)
    const queue = visibleEntries.value.filter((e) => ids.has(e.id))
    let ok = 0
    let fail = 0
    const worker = async () => {
      for (;;) {
        const e = queue.shift()
        if (!e) return
        batchMsg.value = tr('follow.b43a21b3', [ok + fail + 1, count])
        try {
          await createTaskFromCollectionVideo(e.id, templateId)
          ok++
        } catch {
          fail++
        }
      }
    }
    try {
      await Promise.all([worker(), worker(), worker()])
      if (fail === 0) ElMessage.success(tr('follow.cacab942', [ok]))
      else ElMessage.warning(tr('follow.4a686056', [ok, fail]))
      exitBatch()
      await loadAll(true)
    } finally {
      batchBusy.value = false
      batchMsg.value = ''
    }
  })
}

async function batchSkip() {
  if (batchBusy.value || !batchKeys.value.length) return
  batchBusy.value = true
  const ids = new Set(batchKeys.value)
  const queue = visibleEntries.value.filter((e) => ids.has(e.id))
  const total = queue.length
  let ok = 0
  let fail = 0
  const worker = async () => {
    for (;;) {
      const e = queue.shift()
      if (!e) return
      batchMsg.value = tr('follow.bf39d696', [ok + fail + 1, total])
      try {
        await setCollectionVideoState(e.id, 'skipped')
        ok++
      } catch {
        fail++
      }
    }
  }
  try {
    await Promise.all([worker(), worker(), worker()])
    if (fail === 0) ElMessage.success(tr('follow.94c0a739', [ok]))
    else ElMessage.warning(tr('follow.bbb0fb70', [ok, fail]))
    exitBatch()
    await loadAll(true)
  } finally {
    batchBusy.value = false
    batchMsg.value = ''
  }
}

/** 重构确认面板（共用组件）：关联勾选默认不关联；确认后才调用 regenTask */
const {
  regenDialog,
  regenDialogMessage, regenTemplates, regenTemplateId,
  openRegenDialog: onCtxRegen,
  confirmRegenDialog: onRegenOptionsConfirm,
} = useTaskRegenDialog(() => loadAll(true))


function enterTaskBatch(preselect?: TaskVO) {
  closeCardMenu()
  if (batchMode.value) exitBatch()
  taskBatchMode.value = true
  taskBatchKeys.value = preselect ? [preselect.id] : []
  taskBatchMsg.value = ''
}

function exitTaskBatch() {
  taskBatchMode.value = false
  taskBatchKeys.value = []
  taskBatchBusy.value = false
  taskBatchMsg.value = ''
}

function toggleTaskBatchItem(task: TaskVO | undefined) {
  if (!task || taskBatchBusy.value) return
  const i = taskBatchKeys.value.indexOf(task.id)
  if (i >= 0) taskBatchKeys.value.splice(i, 1)
  else taskBatchKeys.value.push(task.id)
}

async function onTaskBatchDone() {
  await loadAll(true)
  void loadCategoriesSafe()
}

async function onCategoriesChanged() {
  await loadCategoriesSafe()
  await loadAll(true)
}

function closeEntryMenu() {
  entryMenu.visible = false
  entryMenu.entry = null
}

function closeCardMenu() {
  cardMenu.visible = false
  cardMenu.task = null
}

function onEntryContextMenu(ev: MouseEvent, e: CollectionEntry) {
  if (batchMode.value || batchBusy.value) return
  ev.preventDefault()
  ev.stopPropagation()
  entryMenu.entry = e
  entryMenu.x = ev.clientX
  entryMenu.y = ev.clientY
  entryMenu.visible = true
}

function onTaskContextMenu(ev: MouseEvent, task: TaskVO | undefined) {
  if (!task) return
  ev.preventDefault()
  ev.stopPropagation()
  cardMenu.task = task
  cardMenu.x = ev.clientX
  cardMenu.y = ev.clientY
  cardMenu.visible = true
}

const entryMenuItems = computed<ContextMenuItem[]>(() => {
  const e = entryMenu.entry
  if (!e) return []
  return buildEntryMenuItems(e, {
    openExternal: (url) => window.open(url, '_blank', 'noopener'),
    restore: () => void applyEntryState(e, 'new'),
    generate: () => doGenerateEntry(e),
    ignore: () => void applyEntryState(e, 'skipped'),
    markViewed: () => void applyEntryState(e, 'viewed'),
    markNew: () => void applyEntryState(e, 'new'),
    batch: () => enterBatch(e),
  })
})

function cardMenuActions(t: TaskVO) {
  return {
    open: () => openTask(t),
    copySummary: () => void copyTaskSummary(t.id),
    continue: () => void continueTaskRequest(t).then((ok) => { if (ok) void loadAll(true) }),
    regen: (target: CardRegenTarget) => void onCtxRegen(t, target),
    category: (cmd: string | number) => void onCategoryCommand(t, cmd),
    manageCategories: () => { catDialogVisible.value = true },
    batch: () => enterTaskBatch(t),
    archive: () => void onArchiveTask(t),
    remove: () => void onDeleteTask(t),
  }
}
const cardMenuBundle = computed(() => {
  const t = cardMenu.task
  return t ? buildCardMenuBundle(t, categories.value, cardMenuActions(t)) : { items: [], quickActions: [] }
})
const cardMenuItems = computed<ContextMenuItem[]>(() => cardMenuBundle.value.items)
const cardQuickActions = computed(() => cardMenuBundle.value.quickActions)

onMounted(async () => {
  void loadCategoriesSafe()
  await loadAll()
  if (lastScrollY > 0) {
    await nextTick()
    if (pageScrollEl.value) pageScrollEl.value.scrollTop = lastScrollY
  }
})
</script>

<template>
  <div class="view-root cp-page" @contextmenu="onPageContextMenu">
    <WorkbenchTopbar
      :channel-mode="true"
      :channel-name="sub?.collectionName || $t('follow.986bdcdb')"
      :channel-platform="sub?.platform || ''"
      :platform-label="platformLabel"
      :follow-badge-count="0"
      :show-follow-badge="false"
      :is-touch="isTouch"
      :account-name="accountName"
      :mode-label="$t('follow.986bdcdb')"
      @back-channel="goBack"
      @go-workbench="router.push('/workbench')"
      @go-history="router.push(withBack('/history', route.fullPath))"
      @go-following="router.push(withBack('/following', route.fullPath))"
      @go-drive="router.push(withBack('/drive', route.fullPath))"
      @account-command="onAccountCmd"
    />

    <div ref="pageScrollEl" class="page-scroll hide-scrollbar" @scroll.passive="onPageScroll">
      <div class="page cp-page-inner">
        <div v-if="loadError" class="cp-error-box">
          <span>{{ loadError }}</span>
          <el-button size="small" @click="loadAll(false)">{{ $t('follow.2d186d1c') }}</el-button>
        </div>
        <div v-else-if="!loaded" v-loading="true" class="cp-loading">{{ $t('follow.1dd79baf') }}</div>
        <template v-else>
          <div class="filter-bar cp-filter-bar">
            <div class="view-switch" role="group" :aria-label="$t('follow.37444b6e')">
              <button type="button" :class="{ on: view === 'list' }" :title="$t('follow.fe8ccd55')" @click="uiPrefs.workbenchView = 'list'">
                <el-icon :size="14"><List /></el-icon>
              </button>
              <button type="button" :class="{ on: view === 'card' }" :title="$t('follow.443e0c4d')" @click="uiPrefs.workbenchView = 'card'">
                <el-icon :size="14"><Grid /></el-icon>
              </button>
              <button type="button" :class="{ on: view === 'gallery' }" :title="$t('follow.eaa60531')" @click="uiPrefs.workbenchView = 'gallery'">
                <el-icon :size="14"><Postcard /></el-icon>
              </button>
            </div>
            <el-select v-model="statusFilter" class="cp-status-select" style="width: 116px" :placeholder="$t('follow.abfd8289')">
              <el-option v-for="f in statusFilters" :key="f.key" :label="f.label" :value="f.key" />
            </el-select>
            <el-select v-model="catFilter" class="cp-cat-select" style="width: 140px" :placeholder="$t('follow.4dc89909')">
              <el-option :label="$t('follow.4dc89909')" value="all" />
              <el-option :label="$t('follow.5add9656')" value="none" />
              <el-option v-for="c in categories" :key="c.id" :label="c.name" :value="c.id" />
            </el-select>
            <div class="cp-filter-spacer" />
            <el-input
              v-model="searchQuery"
              class="cp-search"
              style="width: 220px"
              :placeholder="$t('follow.63552b0c')"
              :prefix-icon="Search"
              clearable
            />
            <span class="muted cp-count">{{ countText }}</span>
          </div>

          <div v-if="!filteredTasks.length" class="cp-empty-tasks">
            <el-empty :description="tasks.length ? $t('follow.3a896fdc') : $t('follow.e661eeb7')" />
          </div>
          <div v-else class="task-grid" :class="[gridClasses, { 'batch-space': taskBatchMode }]">
            <TaskCard
              v-for="it in taskItems"
              :key="it.key"
              :item="it"
              :view="taskViewMode"
              :searching="searching"
              :armed="false"
              :dragging="false"
              :drop-target="false"
              :batch-mode="taskBatchMode"
              :batch-checked="!!it.task && taskBatchKeys.includes(it.task.id)"
              :groups="[]"
              :categories="categories"
              :cover-failed="coverFailed"
              :time-mode="uiPrefs.cardTimeModeFollow"
              :sub-group-count="0"
              :visible-count="0"
              @cover-error="onCoverErrorTask"
              @click="onTaskCardClick($event, it.task)"
              @open="openTask"
              @retry="onRetryTask"
              @archive="onArchiveTask"
              @delete="onDeleteTask"
              @category-command="(cmd: unknown) => onCategoryCommand(it.task, cmd)"
              @toggle-batch="toggleTaskBatchItem(it.task)"
              @contextmenu="onTaskContextMenu($event, it.task)"
            />
          </div>

          <section class="wb-backlog cp-entries" :class="{ 'bl-batch-space': batchMode }">
            <div class="wb-backlog-head cp-entries-head">
              <span class="wb-backlog-title">{{ $t('follow.122ef6b8') }}{{ visibleEntries.length }}{{ $t('common.punct.rparen') }}</span>
              <span class="muted wb-backlog-hint">{{ $t('follow.69b6aed5') }}</span>
              <div style="flex: 1" />
              <el-button
                size="small"
                :type="batchMode ? 'default' : 'primary'"
                plain
                :icon="Operation"
                :disabled="batchBusy"
                @click="batchMode ? exitBatch() : enterBatch()"
              >{{ batchMode ? $t('follow.dd9adc38') : $t('follow.8fbe4a6e') }}</el-button>
            </div>
            <div v-if="!visibleEntries.length" class="cp-empty-entries">
              {{ entries.length ? $t('follow.f7df6835') : $t('follow.a5469879') }}
            </div>
            <div v-else class="wb-backlog-list">
              <div
                v-for="e in visibleEntries"
                :key="e.id"
                class="wb-backlog-row"
                :class="{ 'batch-on': batchMode && batchKeys.includes(e.id) }"
                @click="onEntryRowClick($event, e)"
                @contextmenu="onEntryContextMenu($event, e)"
              >
                <span v-if="batchMode" class="batch-check" :class="{ on: batchKeys.includes(e.id) }">
                  <el-icon v-if="batchKeys.includes(e.id)"><Check /></el-icon>
                </span>
                <div class="wb-bl-cover">
                  <img
                    v-if="e.cover && !entryCoverFailed.has(e.id)"
                    :src="coverDirect(entryCover(e))"
                    referrerpolicy="no-referrer"
                    alt=""
                    @error="onEntryCoverError($event, e)"
                  />
                  <el-icon v-else :size="20"><VideoPlay /></el-icon>
                </div>
                <div class="wb-bl-main">
                  <a
                    v-if="e.videoUrl"
                    class="wb-bl-name wb-bl-name-link"
                    :href="e.videoUrl"
                    target="_blank"
                    rel="noopener"
                    :title="$t('follow.4142556b', [e.title || ''])"
                  >{{ e.title || $t('follow.8ca27eff') }}</a>
                  <div v-else class="wb-bl-name" :title="e.title || ''">{{ e.title || $t('follow.8ca27eff') }}</div>
                  <div class="wb-bl-meta">
                    <span v-if="entryStateLabel(e)" class="cp-entry-state" :class="`st-${e.state}`">{{ entryStateLabel(e) }}</span>
                    <span v-if="e.duration">· {{ fmtDur(e.duration) }}</span>
                    <span v-if="e.publishedAt || e.createdAt">· {{ fmtTime(e.publishedAt || e.createdAt) }}</span>
                  </div>
                </div>
                <div class="wb-bl-actions">
                  <template v-if="e.state === 'skipped'">
                    <el-button size="small" text :disabled="batchMode || batchBusy" @click.stop="applyEntryState(e, 'new')">{{ $t('follow.6ff053a4') }}</el-button>
                  </template>
                  <template v-else>
                    <el-button
                      size="small"
                      type="primary"
                      :loading="creatingIds.has(e.id)"
                      :disabled="batchMode || batchBusy"
                      @click.stop="doGenerateEntry(e)"
                    >{{ $t('follow.a328d9a7') }}</el-button>
                    <el-button size="small" text :disabled="batchMode || batchBusy" @click.stop="applyEntryState(e, 'skipped')">{{ $t('follow.bf836e0e') }}</el-button>
                  </template>
                </div>
              </div>
            </div>
          </section>
        </template>
      </div>
    </div>

    <div v-if="batchMode" class="batch-bar bl-batch-bar">
      <div class="batch-head">
        <el-checkbox
          style="margin-right: 0"
          :model-value="batchAllSelected"
          :indeterminate="batchSomeSelected"
          :disabled="batchBusy"
          @change="toggleBatchAll"
        >{{ $t('follow.631f4dbc') }}</el-checkbox>
        <span class="batch-count">
          <template v-if="batchBusy">{{ batchMsg || $t('follow.143390c5') }}</template>
          <template v-else>{{ $t('follow.f5bf1729') }} {{ batchKeys.length }} / {{ visibleEntries.length }} {{ $t('follow.93998334') }}</template>
        </span>
      </div>
      <div class="batch-actions">
        <el-button size="small" type="primary" :icon="VideoPlay" :disabled="!batchKeys.length || batchBusy" :loading="batchBusy" @click="batchGenerate">{{ $t('follow.78906249') }}</el-button>
        <el-button size="small" :disabled="!batchKeys.length || batchBusy" @click="batchSkip">{{ $t('follow.4557e8b9') }}</el-button>
        <el-button size="small" text :disabled="batchBusy" @click="exitBatch">{{ $t('follow.4cab8ff4') }}</el-button>
      </div>
    </div>

    <CollectionTaskBatchBar
      v-if="taskBatchMode"
      :tasks="sortedTasks"
      :categories="categories"
      :selected-ids="taskBatchKeys"
      :busy="taskBatchBusy"
      :message="taskBatchMsg"
      @update:selected-ids="taskBatchKeys = $event"
      @update:busy="taskBatchBusy = $event"
      @update:message="taskBatchMsg = $event"
      @done="onTaskBatchDone"
      @exit="exitTaskBatch"
      @manage-categories="catDialogVisible = true"
    />
    <CollectionCategoryDialog v-model:visible="catDialogVisible" @changed="onCategoriesChanged" />
    <ContextMenu :visible="entryMenu.visible" :x="entryMenu.x" :y="entryMenu.y" :items="entryMenuItems" @close="closeEntryMenu" />
    <ContextMenu :visible="cardMenu.visible" :x="cardMenu.x" :y="cardMenu.y" :items="cardMenuItems" :quick-actions="cardQuickActions" @close="closeCardMenu" />
    <ContextMenu :visible="blankMenu.visible" :x="blankMenu.x" :y="blankMenu.y" :items="blankMenuItems" @close="blankMenu.visible = false" />
    <FollowTemplatePickDialog v-model:visible="tplPickVisible" @confirm="onTplPickConfirm" @cancel="onTplPickCancel" />
    <RegenOptionsDialog
      v-model="regenDialog.visible"
      :target="regenDialog.target"
      :message="regenDialogMessage" :templates="regenTemplates" :template-id="regenTemplateId"
      @confirm="onRegenOptionsConfirm"
    />
  </div>
</template>

<style scoped src="./collection-page.css"></style>
