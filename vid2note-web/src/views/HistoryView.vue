<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Back, Clock, Delete, Iphone, Monitor, VideoPlay } from '@element-plus/icons-vue'
import { clearHistory, listHistory, removeHistory, type HistoryItemVO } from '@/api/history'
import { PLATFORM_LABELS } from '@/api/types'
import { backLabelOf, readBack, withBack } from '@/utils/nav'

/**
 * 观看历史页（2026-11-13，使用+用户两场景共用）：B站历史记录页风格。
 * 2026-12-17 参考图二改版：去掉左侧时间线列；大封面（左）+ 两行标题 + UP 作者行 + 设备图标/完整日期行 + 右侧删除；
 * 封面右下「已看 / 总长」角标 + 底缘细进度条；「今天/昨天/更早」分组条分隔；
 * 点击进播放器（播放器自身有断点续播）；已下架/删除任务的历史行保留（title=null 显示占位，点击提示）。
 */
const router = useRouter()
const route = useRoute()

/** 2026-12-08「从哪进回哪」：历史页常从工作台/频道页的「历史」按钮进来 → 返回按钮回来源页；
 *  没有 back（直接打开）才回落浏览器后退。 */
const backTo = readBack(route.query)
const backText = computed(() => backLabelOf(backTo) || tr('ui.dbfca2e5'))
function goBack() {
  if (backTo) router.push(backTo)
  else router.back()
}

const items = ref<HistoryItemVO[]>([])
const loading = ref(true)
const page = ref(1)
const pages = ref(1)
const total = ref(0)
const loadingMore = ref(false)

async function load() {
  loading.value = true
  try {
    const p = await listHistory(1)
    items.value = p.records
    page.value = 1
    pages.value = p.pages
    total.value = p.total
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.e5072857'))
  } finally {
    loading.value = false
  }
}

async function loadMore() {
  if (loadingMore.value || page.value >= pages.value) return
  loadingMore.value = true
  try {
    const p = await listHistory(page.value + 1)
    items.value.push(...p.records)
    page.value = p.current
    pages.value = p.pages
    total.value = p.total
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.f8a8c636'))
  } finally {
    loadingMore.value = false
  }
}

function onScroll(e: Event) {
  const el = e.target as HTMLElement
  if (el.scrollTop + el.clientHeight >= el.scrollHeight - 120) void loadMore()
}

/** 分组：今天 / 昨天 / 更早（按本地日期） */
const groups = computed(() => {
  const today = new Date()
  today.setHours(0, 0, 0, 0)
  const yesterday = new Date(today.getTime() - 86400000)
  const out: { label: string; rows: HistoryItemVO[] }[] = [
    { label: tr('ui.7fd3ebe5'), rows: [] },
    { label: tr('ui.1c552904'), rows: [] },
    { label: tr('ui.d6ee5ec5'), rows: [] },
  ]
  for (const it of items.value) {
    const d = new Date(it.watchedAt)
    if (d >= today) out[0].rows.push(it)
    else if (d >= yesterday) out[1].rows.push(it)
    else out[2].rows.push(it)
  }
  return out.filter((g) => g.rows.length)
})

/** 完整观看时间（B站历史记录行样式：2026年12月17日 22:23） */
function fmtWatchedAt(s: string): string {
  const d = new Date(s)
  const p = (n: number) => String(n).padStart(2, '0')
  return tr('ui.6dba5273', [d.getFullYear(), d.getMonth() + 1, d.getDate(), p(d.getHours()), p(d.getMinutes())])
}

/** 作者行：优先 UP 作者名，无作者名回落来源平台标签 */
function authorNameOf(it: HistoryItemVO): string {
  if (it.authorName) return it.authorName
  if (it.platform) return PLATFORM_LABELS[it.platform] || it.platform
  return ''
}

/** 封面角标：已看进度 / 总长（参考图二「00:01 / 00:33」口径） */
function badgeText(it: HistoryItemVO): string {
  if (it.duration) return `${mmss(it.position)} / ${mmss(it.duration)}`
  if (it.position) return mmss(it.position)
  return ''
}

/** 观看端图标：手机 / 桌面（无端信息回落时钟） */
function deviceIcon(it: HistoryItemVO) {
  if (it.device === '手机') return Iphone
  if (it.device === '桌面') return Monitor
  return Clock
}

function mmss(sec: number | null | undefined): string {
  if (sec == null || sec < 0) return '0:00'
  const s = Math.round(sec)
  const m = Math.floor(s / 60)
  return `${m}:${String(s % 60).padStart(2, '0')}`
}

function coverSrc(it: HistoryItemVO): string | null {
  if (!it.coverUrl) return null
  return `/api/tasks/${it.taskId}/cover-proxy`
}

function pct(it: HistoryItemVO): number {
  if (!it.position || !it.duration) return 0
  return Math.min(100, Math.round((it.position / it.duration) * 100))
}

function open(it: HistoryItemVO) {
  if (it.title == null) {
    ElMessage.warning(tr('ui.99652ad2'))
    return
  }
  // 2026-12-08「从哪进回哪」：播放器返回时回到历史列表（而不是工作台）
  router.push(withBack(`/player/${it.taskId}`, route.fullPath))
}

async function removeOne(it: HistoryItemVO) {
  try {
    await removeHistory(it.taskId)
    items.value = items.value.filter((x) => x.taskId !== it.taskId)
    total.value = Math.max(0, total.value - 1)
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.866f0334'))
  }
}

async function doClearAll() {
  try {
    await ElMessageBox.confirm(tr('ui.6632e33d', [total.value]), tr('ui.d44b40db'), {
      type: 'warning',
      confirmButtonText: tr('ui.7ec8f368'),
      cancelButtonText: tr('ui.f2dd4d01'),
    })
  } catch {
    return
  }
  try {
    await clearHistory()
    items.value = []
    total.value = 0
    pages.value = 1
    ElMessage.success(tr('ui.c535d201'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('ui.c89e0991'))
  }
}

onMounted(load)
</script>

<template>
  <div class="view-root">
    <div class="topbar">
      <el-button text :icon="Back" :title="backText" @click="goBack">{{ backText }}</el-button>
      <span class="title">{{ $t('ui.d136f2f2') }}</span>
      <span v-if="total" class="muted count">{{ $t('ui.87887d4d') }} {{ total }} {{ $t('ui.60648611') }}</span>
      <div class="topbar-spacer" />
      <el-button v-if="items.length" class="clear-btn" text type="danger" :icon="Delete" @click="doClearAll">{{ $t('ui.d44b40db') }}</el-button>
    </div>

    <div class="page-scroll" @scroll.passive="onScroll">
      <div class="page">
        <div v-if="loading" class="state-box">
          <el-skeleton style="width: 100%" :rows="6" animated />
        </div>
        <el-empty v-else-if="!items.length" :description="$t('ui.f3888ae9')" />

        <template v-else>
          <section v-for="g in groups" :key="g.label" class="group">
            <div class="group-bar">{{ g.label }}</div>
            <div
              v-for="it in g.rows"
              :key="it.taskId"
              class="h-row"
              :class="{ gone: it.title == null }"
              @click="open(it)"
            >
              <div class="cover">
                <img
                  v-if="coverSrc(it)"
                  :src="coverSrc(it)!"
                  referrerpolicy="no-referrer"
                  loading="lazy"
                  alt=""
                  @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
                />
                <div v-else class="cover-ph"><el-icon :size="24"><VideoPlay /></el-icon></div>
                <span
                  v-if="badgeText(it)"
                  class="dur"
                  :title="it.duration ? $t('ui.ba1f30a3', [mmss(it.position), mmss(it.duration)]) : $t('ui.98770dcd', [mmss(it.position)])"
                >{{ badgeText(it) }}</span>
                <div v-if="it.duration" class="cover-bar">
                  <span class="cover-bar-in" :style="{ width: pct(it) + '%' }" />
                </div>
              </div>
              <div class="info">
                <div class="row-title" :class="{ gone: it.title == null }">{{ it.title || $t('ui.4882a4e7') }}</div>
                <div v-if="authorNameOf(it)" class="meta-line author-line">
                  <span class="up-badge">{{ it.authorName ? 'UP' : $t('ui.116f1582') }}</span>
                  <span class="author-name">{{ authorNameOf(it) }}</span>
                </div>
                <div class="meta-line time-line" :title="it.device ? $t('ui.299e6ccf', [it.device]) : undefined">
                  <el-icon class="meta-ico"><component :is="deviceIcon(it)" /></el-icon>
                  <span class="watched-at">{{ fmtWatchedAt(it.watchedAt) }}</span>
                </div>
              </div>
              <el-button class="row-del" text :icon="Delete" :title="$t('ui.43441b22')" @click.stop="removeOne(it)" />
            </div>
          </section>
          <div v-if="page < pages" class="more-hint">{{ loadingMore ? $t('ui.48180297') : $t('ui.1f51f299') }}</div>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.view-root {
  height: 100%;
  display: flex;
  flex-direction: column;
}
.topbar {
  height: 52px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}
.title {
  font-weight: 600;
  color: var(--v2n-heading);
}
.count {
  font-size: 12px;
}
.topbar-spacer {
  flex: 1;
}
.page-scroll {
  flex: 1;
  overflow-y: auto;
}
.page {
  max-width: 860px;
  margin: 0 auto;
  padding: 6px 18px 24px;
}
.state-box {
  padding: 20px 0;
}
.group {
  margin-bottom: 8px;
}
/* 分组标题（参考图二「今天」：大字加粗 + 下划线分隔） */
.group-bar {
  font-size: 16px;
  font-weight: 700;
  color: var(--v2n-heading);
  padding: 14px 0 8px;
  border-bottom: 1px solid var(--v2n-border);
  margin-bottom: 2px;
}
.h-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 6px;
  margin: 0 -6px;
  border-bottom: 1px solid color-mix(in srgb, var(--v2n-border) 65%, transparent);
  border-radius: 8px;
  cursor: pointer;
}
.h-row:last-child {
  border-bottom: none;
}
.h-row:hover {
  background: var(--v2n-panel-2);
}
.h-row:hover .row-del {
  opacity: 1;
}
.cover {
  width: 180px;
  aspect-ratio: 16 / 9;
  border-radius: 10px;
  overflow: hidden;
  background: var(--v2n-panel-2);
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--v2n-text-dim);
  flex: none;
  position: relative;
}
.cover img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.cover-ph {
  display: flex;
  align-items: center;
  justify-content: center;
}
/* 封面右下角标：已看进度 / 总长（参考图二） */
.dur {
  position: absolute;
  right: 6px;
  bottom: 8px;
  background: rgba(0, 0, 0, 0.72);
  color: #fff;
  font-size: 11px;
  line-height: 16px;
  border-radius: 5px;
  padding: 1px 6px;
  font-variant-numeric: tabular-nums;
}
/* 封面底缘细进度条 */
.cover-bar {
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 3px;
  background: rgba(0, 0, 0, 0.28);
}
.cover-bar-in {
  display: block;
  height: 100%;
  background: var(--v2n-accent);
  border-radius: 0 2px 2px 0;
}
.info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
/* 标题：两行截断（参考图二，不再单行省略） */
.row-title {
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--v2n-text);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  word-break: break-word;
}
.row-title.gone {
  color: var(--v2n-text-dim);
  font-weight: 400;
}
.meta-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--v2n-text-dim);
  min-width: 0;
}
.author-line {
  margin-top: 2px;
}
.up-badge {
  flex: none;
  font-size: 10px;
  font-weight: 600;
  line-height: 15px;
  padding: 0 4px;
  border-radius: 4px;
  background: var(--v2n-panel-2);
  color: var(--v2n-text-dim);
}
.author-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.meta-ico {
  font-size: 13px;
  flex: none;
}
.watched-at {
  font-variant-numeric: tabular-nums;
}
.row-del {
  flex: none;
  opacity: 0;
  transition: opacity 0.15s, color 0.15s;
  color: var(--v2n-text-dim);
  padding: 6px;
}
.row-del:hover {
  color: var(--el-color-danger, #f56c6c);
}
.more-hint {
  text-align: center;
  color: var(--v2n-text-dim);
  font-size: 12px;
  padding: 12px 0;
}

/* ---------- 手机端（参考图二：居中标题+左返回箭头、大封面两行标题、紧凑信息列） ---------- */
@media (max-width: 768px) {
  .page {
    padding: 4px 12px 20px;
  }
  .topbar {
    position: relative;
    height: 52px;
    padding: 0 8px;
    gap: 4px;
  }
  .topbar > .el-button:first-child {
    padding: 6px 8px 6px 4px;
    z-index: 1;
  }
  /* 返回钮只留箭头（标题居中后左侧让位，参考图二） */
  .topbar > .el-button:first-child :deep(span) {
    display: none;
  }
  .title {
    position: absolute;
    left: 50%;
    top: 50%;
    transform: translate(-50%, -50%);
    font-size: 17px;
    white-space: nowrap;
  }
  .count {
    display: none;
  }
  .clear-btn {
    margin-left: auto;
    padding: 6px 4px;
    font-size: 13px;
    z-index: 1;
  }
  .group-bar {
    padding: 12px 0 8px;
  }
  .h-row {
    gap: 10px;
    padding: 12px 4px;
    margin: 0 -4px;
  }
  .cover {
    width: clamp(128px, 40vw, 150px);
  }
  .row-title {
    font-size: 14px;
    line-height: 1.38;
  }
  .row-del {
    opacity: 1; /* 触屏无 hover：删除按钮常显 */
    padding: 4px;
  }
  .meta-line {
    font-size: 11.5px;
    gap: 3px;
  }
}
</style>
