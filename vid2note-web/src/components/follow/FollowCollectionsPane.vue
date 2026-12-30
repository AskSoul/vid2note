<script setup lang="ts">
import { t as tr } from '@/i18n'
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  addCollection,
  backfillCollection,
  checkCollection,
  checkCollectionsDue,
  listCollections,
  removeCollection,
  resolveCollection,
  setCollectionEnabled,
  skipAllCollectionNew,
  type CollectionCheckDueResult,
  type CollectionSubscription,
  type ResolvedCollection,
} from '@/api/followCollections'
import type { UnsubscribeGroupMode, UnsubscribeTaskAction } from '@/api/follow'
import FollowCollectionAddDialog from './FollowCollectionAddDialog.vue'
import FollowCollectionCard from './FollowCollectionCard.vue'
import UnsubscribeDialog from './UnsubscribeDialog.vue'

/** 订阅页「合集」板块：已订阅合集卡片列表 + 添加弹窗 + 详情弹窗 */
const props = defineProps<{
  defaultBackfill?: number
}>()

const emit = defineEmits<{
  (e: 'counts', payload: { count: number; newCount: number }): void
  (e: 'added'): void
}>()

const collections = ref<CollectionSubscription[]>([])
const loading = ref(true)
const loaded = ref(false)
const loadError = ref('')
const checking = ref(false)
const busyIds = reactive(new Set<number>())
const retryingId = ref<number | null>(null)

const resolveBusy = ref(false)
const resolveError = ref('')
const resolved = ref<ResolvedCollection | null>(null)
const addVisible = ref(false)
const addBusy = ref(false)

const route = useRoute()
const router = useRouter()

function emitCounts() {
  const newCount = collections.value.reduce((n, s) => n + (s.newCount || 0), 0)
  emit('counts', { count: collections.value.length, newCount })
}

async function load(silent = false) {
  if (!silent) loading.value = true
  loadError.value = ''
  try {
    collections.value = await listCollections()
    loaded.value = true
    emitCounts()
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : tr('follow.0b87f8da')
  } finally {
    loading.value = false
  }
}

async function reload() {
  await load(true)
}

async function checkDue(manual = false) {
  if (checking.value) return
  if (!loaded.value) await load(true)
  if (loadError.value) {
    if (manual) ElMessage.error(loadError.value)
    return
  }
  if (!collections.value.length) {
    if (manual) ElMessage.info(tr('follow.c8c4f2bd'))
    return
  }
  checking.value = true
  try {
    // 手动「检查更新」强制全量（#106）；自动检查保持冷却/退避/上限逻辑
    const r = await checkCollectionsDue(manual)
    handleDueResult(r, manual)
    await load(true)
  } catch (e) {
    const msg = e instanceof Error ? e.message : tr('follow.f822d68c')
    if (manual) ElMessage.error(tr('follow.e22112a4', [msg]))
  } finally {
    checking.value = false
  }
}

function handleDueResult(r: CollectionCheckDueResult, manual: boolean) {
  if (!manual) return
  if ((r.added || 0) > 0) {
    ElMessage.success(tr('follow.8cb3eb37', [r.added]))
    return
  }
  if ((r.failed || 0) > 0) {
    const first = (r.results || []).find((x) => x.error)?.error || tr('follow.b43932e5')
    ElMessage.error(tr('follow.e22112a4', [first.slice(0, 100)]))
    return
  }
  ElMessage.success(tr('follow.9316ea22'))
}

async function openResolve(raw: string) {
  if (resolveBusy.value) return
  resolveBusy.value = true
  resolveError.value = ''
  try {
    const r = await resolveCollection(raw)
    resolved.value = r
    addVisible.value = true
  } catch (e) {
    resolveError.value = e instanceof Error ? e.message : tr('follow.7c4ddfa4')
  } finally {
    resolveBusy.value = false
  }
}

async function confirmAdd(payload: { backfill: number }) {
  const r = resolved.value
  if (!r || addBusy.value) return
  addBusy.value = true
  try {
    const backfill = payload.backfill > 0 ? payload.backfill : 0
    await addCollection({
      sourceUrl: r.sourceUrl,
      collectionName: r.collectionName,
      ownerName: r.ownerName,
      cover: r.cover,
      backfill,
    })
    addVisible.value = false
    resolved.value = null
    ElMessage.success(
      backfill > 0 ? tr('follow.55a8167d', [backfill]) : tr('follow.52ede276'),
    )
    emit('added')
    await load(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.d142224a'))
  } finally {
    addBusy.value = false
  }
}

function openDetail(s: CollectionSubscription) {
  router.push({ path: `/collection/${s.id}`, query: { back: route.fullPath } })
}

/** 手动检查单卡（#106：始终 force=true 跳过冷却/退避）；retry=true 仅用于错误行「重试」按钮态 */
async function doCheck(s: CollectionSubscription, retry = false) {
  if (busyIds.has(s.id)) return
  busyIds.add(s.id)
  if (retry) retryingId.value = s.id
  const who = s.collectionName || s.collectionId
  try {
    const r = await checkCollection(s.id, true)
    ElMessage.success(tr('follow.4b340fa8', [who, (r.message || '').replace(/^ok:\s*/, '') || tr('follow.10ec6c57')]))
    await load(true)
  } catch (e) {
    ElMessage.error(tr('follow.2d67d635', [who, e instanceof Error ? e.message : tr('follow.2ee71b5d')]))
    await load(true)
  } finally {
    busyIds.delete(s.id)
    if (retry) retryingId.value = null
  }
}

async function doBackfill(s: CollectionSubscription) {
  if (busyIds.has(s.id)) return
  busyIds.add(s.id)
  const who = s.collectionName || s.collectionId
  const n = Math.min(Math.max(props.defaultBackfill && props.defaultBackfill > 0 ? props.defaultBackfill : 10, 1), 50)
  try {
    const r = await backfillCollection(s.id, n)
    ElMessage.success(tr('follow.2796945e', [who, (r.message || tr('follow.27f40818', [r.added])).replace(/^回填完成，?/, '')]))
    await load(true)
  } catch (e) {
    ElMessage.error(tr('follow.5b826638', [who, e instanceof Error ? e.message : tr('follow.2ee71b5d')]))
  } finally {
    busyIds.delete(s.id)
  }
}

async function toggleEnabled(s: CollectionSubscription) {
  try {
    await setCollectionEnabled(s.id, !s.enabled)
    await load(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

const unsubTarget = ref<CollectionSubscription | null>(null)
const unsubVisible = ref(false)
const unsubBusy = ref(false)
function doRemove(s: CollectionSubscription) {
  unsubTarget.value = s
  unsubVisible.value = true
}
async function confirmRemove(payload: { action: UnsubscribeTaskAction; groupMode: UnsubscribeGroupMode }) {
  const s = unsubTarget.value
  if (!s || unsubBusy.value) return
  unsubBusy.value = true
  try {
    await removeCollection(s.id, { generatedTaskAction: payload.action, groupMode: payload.groupMode })
    unsubVisible.value = false
    ElMessage.success(tr('follow.f201a498'))
    await load(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.4930d7f7'))
  } finally {
    unsubBusy.value = false
  }
}

async function doSkipAll(s: CollectionSubscription) {
  try {
    const n = await skipAllCollectionNew(s.id)
    ElMessage.success(tr('follow.94c0a739', [n]))
    await load(true)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('follow.0ac7e43b'))
  }
}

onMounted(() => {
  void load()
})

defineExpose({ openResolve, checkDue, reload })
</script>

<template>
  <div class="col-pane">
    <div class="col-pane-head">
      <div class="col-pane-title-wrap">
        <span class="col-pane-title">{{ $t('follow.83a86e9a') }}</span>
        <span class="col-pane-hint">{{ $t('follow.80fdfaf7') }}</span>
      </div>
    </div>

    <div v-if="resolveBusy" class="col-pane-resolving">{{ $t('follow.7cc7cb35') }}</div>
    <div v-else-if="resolveError" class="col-pane-error-box">
      <span>{{ resolveError }}</span>
      <el-button size="small" text @click="resolveError = ''">{{ $t('follow.2fbfabae') }}</el-button>
    </div>

    <div v-if="loading" v-loading="true" class="col-pane-loading">{{ $t('follow.6d1e974f') }}</div>
    <div v-else-if="loadError" class="col-pane-error-box">
      <span>{{ loadError }}</span>
      <el-button size="small" @click="load()">{{ $t('follow.2d186d1c') }}</el-button>
    </div>
    <div v-else-if="!collections.length" class="col-pane-empty">
      {{ $t('follow.a7f31644') }}
    </div>
    <div v-else class="col-pane-grid">
      <FollowCollectionCard
        v-for="s in collections"
        :key="s.id"
        :sub="s"
        :busy="busyIds.has(s.id)"
        :retrying="retryingId === s.id"
        @view="openDetail(s)"
        @check="doCheck(s)"
        @retry="doCheck(s, true)"
        @backfill="doBackfill(s)"
        @toggle-enabled="toggleEnabled(s)"
        @remove="doRemove(s)"
        @skip-all="doSkipAll(s)"
      />
    </div>

    <FollowCollectionAddDialog
      v-model:visible="addVisible"
      :resolved="resolved"
      :default-backfill="defaultBackfill"
      :loading="addBusy"
      @confirm="confirmAdd"
      @cancel="resolved = null"
    />

    <UnsubscribeDialog
      v-model="unsubVisible"
      kind="collection"
      :display-name="unsubTarget?.collectionName || unsubTarget?.collectionId || ''"
      :generated-task-count="unsubTarget?.generatedTaskCount || 0"
      :busy="unsubBusy"
      @confirm="confirmRemove"
    />

  </div>
</template>

<style scoped>
.col-pane {
  min-width: 0;
}
.col-pane-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  margin-bottom: 12px;
}
.col-pane-title-wrap {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
  min-width: 0;
}
.col-pane-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--v2n-text);
}
.col-pane-hint {
  font-size: 12px;
  color: var(--v2n-text-dim, #889);
}
.col-pane-resolving,
.col-pane-loading {
  padding: 14px;
  text-align: center;
  font-size: 13px;
  color: var(--v2n-text-dim, #889);
}
.col-pane-error-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 12px 14px;
  margin-bottom: 10px;
  border: 1px solid rgba(245, 108, 108, 0.4);
  border-radius: 8px;
  background: rgba(245, 108, 108, 0.06);
  color: #f56c6c;
  font-size: 13px;
  word-break: break-word;
}
.col-pane-empty {
  padding: 24px 20px;
  text-align: center;
  font-size: 13px;
  line-height: 1.7;
  color: var(--v2n-text-dim, #889);
  background: var(--v2n-panel, #fff);
  border: 1px dashed var(--v2n-border, #dfe3ea);
  border-radius: 10px;
}
.col-pane-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(300px, 1fr));
  gap: 12px;
}
@media (max-width: 768px) {
  .col-pane-grid {
    grid-template-columns: 1fr;
    gap: 10px;
  }
}
</style>
