<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Back, Delete, VideoPlay } from '@element-plus/icons-vue'
import { clearHistory, listHistory, removeHistory, type HistoryItemVO } from '@/api/history'
import { useAuthStore } from '@/stores/auth'
import { backLabelOf, readBack, withBack } from '@/utils/nav'

/**
 * 观看历史页（2026-11-13，使用+用户两场景共用）：B站历史记录页风格。
 * 时间线布局：左时间 HH:MM + 竖线节点，「今天/昨天/更早」分组条分隔；
 * 每项=封面缩略图+标题+进度条+删除；点击进播放器（播放器自身有断点续播）。
 * 已下架/删除任务的历史行保留（title=null 显示占位，点击提示）。
 */
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

/** 2026-12-08「从哪进回哪」：历史页常从工作台/频道页的「历史」按钮进来 → 返回按钮回来源页；
 *  没有 back（直接打开）才回落浏览器后退。 */
const backTo = readBack(route.query)
const backText = computed(() => backLabelOf(backTo) || '返回')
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
    ElMessage.error(e instanceof Error ? e.message : '加载历史失败')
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
    ElMessage.error(e instanceof Error ? e.message : '加载更多失败')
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
    { label: '今天', rows: [] },
    { label: '昨天', rows: [] },
    { label: '更早', rows: [] },
  ]
  for (const it of items.value) {
    const d = new Date(it.watchedAt)
    if (d >= today) out[0].rows.push(it)
    else if (d >= yesterday) out[1].rows.push(it)
    else out[2].rows.push(it)
  }
  return out.filter((g) => g.rows.length)
})

function hhmm(s: string): string {
  const d = new Date(s)
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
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
    ElMessage.warning('该视频已下架或已删除')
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
    ElMessage.error(e instanceof Error ? e.message : '删除失败')
  }
}

async function doClearAll() {
  try {
    await ElMessageBox.confirm(`清空全部 ${total.value} 条观看记录？此操作不可恢复。`, '清空历史', {
      type: 'warning',
      confirmButtonText: '清空',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await clearHistory()
    items.value = []
    total.value = 0
    pages.value = 1
    ElMessage.success('已清空')
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '清空失败')
  }
}

onMounted(load)
</script>

<template>
  <div class="view-root">
    <div class="topbar">
      <el-button text :icon="Back" @click="goBack">{{ backText }}</el-button>
      <span class="title">历史记录</span>
      <span v-if="total" class="muted count">共 {{ total }} 条</span>
      <div style="flex: 1" />
      <el-button v-if="items.length" text type="danger" :icon="Delete" @click="doClearAll">清空历史</el-button>
    </div>

    <div class="page-scroll" @scroll.passive="onScroll">
      <div class="page">
        <div v-if="loading" class="state-box">
          <el-skeleton style="width: 100%" :rows="6" animated />
        </div>
        <el-empty v-else-if="!items.length" description="暂无观看记录" />

        <template v-else>
          <section v-for="g in groups" :key="g.label" class="group">
            <div class="group-bar">{{ g.label }}</div>
            <div
              v-for="it in g.rows"
              :key="it.taskId"
              class="h-row"
              @click="open(it)"
            >
              <div class="t-col">
                <span class="t-time">{{ hhmm(it.watchedAt) }}</span>
                <span class="t-dot" />
              </div>
              <div class="cover">
                <img
                  v-if="coverSrc(it)"
                  :src="coverSrc(it)!"
                  referrerpolicy="no-referrer"
                  loading="lazy"
                  alt=""
                  @error="(e: Event) => ((e.target as HTMLImageElement).style.display = 'none')"
                />
                <div v-else class="cover-ph"><el-icon :size="22"><VideoPlay /></el-icon></div>
                <span v-if="it.duration" class="dur">{{ mmss(it.duration) }}</span>
              </div>
              <div class="info">
                <div class="row-title" :class="{ gone: it.title == null }">{{ it.title || '视频已下架或删除' }}</div>
                <div class="progress-line">
                  <span class="pos">看到 {{ mmss(it.position) }}</span>
                  <span v-if="it.duration" class="sep">/ {{ mmss(it.duration) }}</span>
                  <span v-if="it.device" class="dev">{{ it.device }}</span>
                </div>
                <div class="bar"><span class="bar-in" :style="{ width: pct(it) + '%' }" /></div>
              </div>
              <el-button class="row-del" text :icon="Delete" @click.stop="removeOne(it)" />
            </div>
          </section>
          <div v-if="page < pages" class="more-hint">{{ loadingMore ? '加载中…' : '上滑加载更多' }}</div>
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
.page-scroll {
  flex: 1;
  overflow-y: auto;
}
.page {
  max-width: 860px;
  margin: 0 auto;
  padding: 18px;
}
.state-box {
  padding: 20px 0;
}
.group {
  margin-bottom: 18px;
}
.group-bar {
  font-size: 13px;
  font-weight: 600;
  color: var(--v2n-text-dim);
  padding: 6px 0 10px;
  border-bottom: 1px solid var(--v2n-border);
  margin-bottom: 4px;
}
.h-row {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--v2n-border);
  cursor: pointer;
  position: relative;
}
.h-row:hover {
  background: var(--v2n-panel-2);
}
.h-row:hover .row-del {
  opacity: 1;
}
/* 时间线列：时间 + 竖线节点 */
.t-col {
  width: 52px;
  flex: none;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  align-self: stretch;
  justify-content: flex-start;
  padding-top: 4px;
}
.t-time {
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
.t-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--v2n-border);
  position: relative;
}
.t-dot::after {
  content: '';
  position: absolute;
  top: 9px;
  left: 3px;
  width: 1px;
  bottom: -18px;
  background: var(--v2n-border);
}
.cover {
  width: 150px;
  aspect-ratio: 16 / 9;
  border-radius: 8px;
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
.dur {
  position: absolute;
  right: 4px;
  bottom: 4px;
  background: rgba(0, 0, 0, 0.6);
  color: #fff;
  font-size: 11px;
  border-radius: 4px;
  padding: 1px 5px;
}
.info {
  flex: 1;
  min-width: 0;
}
.row-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--v2n-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.row-title.gone {
  color: var(--v2n-text-dim);
  font-weight: 400;
}
.progress-line {
  display: flex;
  gap: 6px;
  align-items: baseline;
  margin-top: 4px;
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.pos {
  color: var(--v2n-accent);
}
.dev {
  margin-left: auto;
}
.bar {
  margin-top: 6px;
  height: 4px;
  border-radius: 2px;
  background: var(--v2n-border);
  overflow: hidden;
}
.bar-in {
  display: block;
  height: 100%;
  background: var(--el-color-primary);
  border-radius: 2px;
}
.row-del {
  opacity: 0;
  transition: opacity 0.15s;
  flex: none;
}
.more-hint {
  text-align: center;
  color: var(--v2n-text-dim);
  font-size: 12px;
  padding: 12px 0;
}

/* ---------- 手机端 ---------- */
@media (max-width: 768px) {
  .page {
    padding: 12px;
  }
  .topbar {
    padding: 0 12px;
    gap: 6px;
  }
  .cover {
    width: 116px;
  }
  .t-col {
    width: 42px;
  }
  .row-del {
    opacity: 1; /* 触屏无 hover：删除按钮常显 */
  }
}
</style>
