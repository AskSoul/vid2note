<script setup lang="ts">
import { t as tr } from '@/i18n'
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Back, Delete, Download, Edit, Plus, Search, Star, StarFilled } from '@element-plus/icons-vue'
import { backLabelOf, readBack, withBack } from '@/utils/nav'
import {
  createWordbook,
  deleteWord,
  deleteWordbook,
  listWordbooks,
  listWords,
  renameWordbook,
  saveWordbookOrder,
  selectWordbook,
  type WordVO,
  type WordbookVO,
} from '@/api/learn'

/**
 * 生词本（多本管理）：
 * - 封面网格：名称 / 生词预览 / 词数 / 创建时间，长按封面拖动调整顺序（全量落库 board_order）；
 *   「收词中」的那本是查词收藏的目标（学习模式点词 ⭐ 收进这本），默认选中初始的「默认生词本」；
 * - 点进生词本：查看本内生词（搜索/移除），顶部可导出纯单词 TXT。
 */
const router = useRouter()
const route = useRoute()

const view = ref<'home' | 'detail'>('home')
const books = ref<WordbookVO[]>([])
const activeBook = ref<WordbookVO | null>(null)
const words = ref<WordVO[]>([])
const loading = ref(true)
const loadError = ref('')
const query = ref('')
const exportingId = ref<number | null>(null)

const selectedBook = computed(() => books.value.find((b) => b.selected) || null)

async function loadBooks() {
  loading.value = true
  loadError.value = ''
  try {
    books.value = await listWordbooks()
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : tr('learn.d1eed79d')
  } finally {
    loading.value = false
  }
}

async function loadWords() {
  if (!activeBook.value) return
  loading.value = true
  loadError.value = ''
  try {
    words.value = await listWords(undefined, { bookId: activeBook.value.id })
  } catch (e) {
    loadError.value = e instanceof Error ? e.message : tr('learn.d1eed79d')
  } finally {
    loading.value = false
  }
}

onMounted(async () => {
  await loadBooks()
  // URL ?book=N：刷新后直接回到该生词本详情
  const bid = Number(route.query.book)
  const target = bid ? books.value.find((b) => b.id === bid) : null
  if (target) openBook(target, false)
})

function openBook(b: WordbookVO, sync = true) {
  if (suppressClick) {
    suppressClick = false
    return
  }
  activeBook.value = b
  view.value = 'detail'
  query.value = ''
  // query 必须 ...route.query 展开：直接覆盖成 { book } 会把 back 等参数冲掉（2026-12-08）
  if (sync) router.replace({ query: { ...route.query, book: String(b.id) } })
  void loadWords()
}

/** 2026-12-08「从哪进回哪」：有 ?back= 时（从频道页等进来）返回来源页，否则回工作台/素材库 */
const backTo = readBack(route.query)
const exitLabel = computed(() => backLabelOf(backTo) || tr('learn.19179fd4'))

function back() {
  if (view.value === 'detail') {
    view.value = 'home'
    activeBook.value = null
    // 回到本页首页时保留 back（否则刷新后「从哪进回哪」的来源就丢了）
    router.replace({ query: backTo ? { back: route.query.back as string } : {} })
    void loadBooks()
  } else {
    router.push(backTo || '/workbench')
  }
}

const filtered = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return words.value
  return words.value.filter(
    (r) => r.word.toLowerCase().includes(q) || (r.lemma || '').toLowerCase().includes(q),
  )
})

async function remove(row: WordVO) {
  try {
    await deleteWord(row.id)
    words.value = words.value.filter((r) => r.id !== row.id)
    if (activeBook.value && activeBook.value.wordCount > 0) activeBook.value.wordCount--
    ElMessage.success(tr('learn.9d976048'))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2f2b9e45'))
  }
}

/* ---------- 新建 / 重命名 / 选择 / 删除 ---------- */

async function createBook() {
  try {
    const { value } = await ElMessageBox.prompt(tr('learn.602b2264'), tr('learn.c616649f'), {
      confirmButtonText: tr('learn.5bde7b24'),
      cancelButtonText: tr('learn.89b0e4bc'),
      inputValidator: nameValidator,
    })
    const b = await createWordbook(value.trim())
    books.value = [...books.value, b]
    ElMessage.success(tr('learn.895e9d48', [b.name]))
  } catch {
    /* 取消 */
  }
}

async function renameBook(b: WordbookVO) {
  try {
    const { value } = await ElMessageBox.prompt(tr('learn.a7b6dc9e'), tr('learn.10fbc9e5'), {
      confirmButtonText: tr('learn.2f817fcd'),
      cancelButtonText: tr('learn.89b0e4bc'),
      inputValue: b.name,
      inputValidator: nameValidator,
    })
    const updated = await renameWordbook(b.id, value.trim())
    b.name = updated.name
    if (activeBook.value?.id === b.id) activeBook.value.name = updated.name
    ElMessage.success(tr('learn.543754b8'))
  } catch {
    /* 取消 */
  }
}

async function chooseBook(b: WordbookVO) {
  try {
    await selectWordbook(b.id)
    books.value = books.value.map((x) => ({ ...x, selected: x.id === b.id }))
    ElMessage.success(tr('learn.132115dd', [b.name]))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.f62e5514'))
  }
}

async function removeBook(b: WordbookVO) {
  try {
    await ElMessageBox.confirm(
      tr('learn.2e3b742e', [b.name, b.wordCount]),
      tr('learn.7616c770'),
      { confirmButtonText: tr('learn.c390ca0b'), cancelButtonText: tr('learn.89b0e4bc'), type: 'warning' },
    )
  } catch {
    return
  }
  try {
    await deleteWordbook(b.id)
    books.value = books.value.filter((x) => x.id !== b.id)
    // 与后端一致：删的是当前收词本时自动选中排序第一的剩余本
    if (b.selected) {
      const first = [...books.value].sort((x, y) => x.boardOrder - y.boardOrder || x.id - y.id)[0]
      if (first) first.selected = true
    }
    ElMessage.success(tr('learn.840ba338', [b.name]))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.2f2b9e45'))
  }
}

function nameValidator(v: string) {
  const n = v.trim()
  if (!n) return tr('learn.986768b4')
  if (n.length > 32) return tr('learn.fca223df')
  return true
}

/* ---------- 导出（纯单词 TXT，一词一行） ---------- */

async function exportBook(b: WordbookVO) {
  if (exportingId.value != null) return
  exportingId.value = b.id
  try {
    const rows = activeBook.value?.id === b.id ? words.value : await listWords(undefined, { bookId: b.id })
    if (!rows.length) {
      ElMessage.warning(tr('learn.2cfb049b'))
      return
    }
    const text = rows.map((r) => r.word).join('\r\n') + '\r\n'
    const url = URL.createObjectURL(new Blob([text], { type: 'text/plain;charset=utf-8' }))
    const a = document.createElement('a')
    a.href = url
    a.download = `${b.name.replace(/[\\/:*?"<>|]/g, '_')}.txt`
    a.click()
    URL.revokeObjectURL(url)
    ElMessage.success(tr('learn.3915cb92', [rows.length]))
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : tr('learn.b90d5b8f'))
  } finally {
    exportingId.value = null
  }
}

/* ---------- 长按拖动排序（与工作台同款手机式交互：长按 500ms 进入，超 12px 视为滚动意图） ---------- */

const draggingId = ref<number | null>(null)
const dragOffset = ref({ x: 0, y: 0 })
let pressTimer: number | undefined
let startXY = { x: 0, y: 0 }
let lastXY = { x: 0, y: 0 }
let suppressClick = false

function onCardPointerDown(e: PointerEvent, b: WordbookVO) {
  if (e.pointerType === 'mouse' && e.button !== 0) return
  const target = e.target as HTMLElement | null
  if (target?.closest('button, a, input, .wb-actions')) return
  startXY = { x: e.clientX, y: e.clientY }
  lastXY = { ...startXY }
  window.addEventListener('pointermove', onDragPointerMove)
  window.addEventListener('pointerup', onDragPointerUp)
  window.addEventListener('pointercancel', onDragPointerUp)
  pressTimer = window.setTimeout(() => {
    draggingId.value = b.id
    dragOffset.value = { x: 0, y: 0 }
    suppressClick = true
    document.addEventListener('touchmove', preventTouch, { passive: false })
  }, 500)
}

function onDragPointerMove(e: PointerEvent) {
  lastXY = { x: e.clientX, y: e.clientY }
  if (draggingId.value == null) {
    // 未进入拖动态：位移超阈值 = 滚动意图，取消长按
    if (Math.hypot(e.clientX - startXY.x, e.clientY - startXY.y) > 12) clearPress()
    return
  }
  e.preventDefault()
  dragOffset.value = { x: e.clientX - startXY.x, y: e.clientY - startXY.y }
}

function onDragPointerUp() {
  clearPress()
  window.removeEventListener('pointermove', onDragPointerMove)
  window.removeEventListener('pointerup', onDragPointerUp)
  window.removeEventListener('pointercancel', onDragPointerUp)
  document.removeEventListener('touchmove', preventTouch)
  if (draggingId.value != null) finishDrag()
}

function finishDrag() {
  const id = draggingId.value
  draggingId.value = null
  // 落点检测：elementsFromPoint 跳过跟随指针的拖动卡，取其下方第一张封面卡
  const stack = document.elementsFromPoint(lastXY.x, lastXY.y)
  const targetEl = stack
    .map((el) => el.closest('.wb-card') as HTMLElement | null)
    .find((el) => el && el.dataset.id && Number(el.dataset.id) !== id)
  window.setTimeout(() => (suppressClick = false), 350)
  if (!targetEl) return
  const targetId = Number(targetEl.dataset.id)
  const fromIdx = books.value.findIndex((b) => b.id === id)
  let toIdx = books.value.findIndex((b) => b.id === targetId)
  if (fromIdx < 0 || toIdx < 0 || fromIdx === toIdx) return
  const arr = [...books.value]
  const [moved] = arr.splice(fromIdx, 1)
  toIdx = arr.findIndex((b) => b.id === targetId)
  arr.splice(toIdx, 0, moved)
  books.value = arr.map((b, i) => ({ ...b, boardOrder: i }))
  saveWordbookOrder(books.value.map((b) => b.id)).catch(() => ElMessage.error(tr('learn.f7e98a4f')))
}

function clearPress() {
  window.clearTimeout(pressTimer)
  pressTimer = undefined
}

function preventTouch(e: TouchEvent) {
  if (draggingId.value != null) e.preventDefault()
}

function dragStyle(b: WordbookVO) {
  if (draggingId.value !== b.id) return {}
  return { transform: `translate(${dragOffset.value.x}px, ${dragOffset.value.y}px)` }
}

onBeforeUnmount(() => {
  clearPress()
  window.removeEventListener('pointermove', onDragPointerMove)
  window.removeEventListener('pointerup', onDragPointerUp)
  window.removeEventListener('pointercancel', onDragPointerUp)
  document.removeEventListener('touchmove', preventTouch)
})

function formatDate(ts: string) {
  return ts ? ts.slice(0, 10) : ''
}
</script>

<template>
  <div class="view-root">
    <div class="topbar">
      <el-button text :icon="Back" @click="back">{{ view === 'detail' ? $t('learn.b2481848') : exitLabel }}</el-button>
      <span class="page-title">{{ view === 'detail' ? activeBook?.name : $t('learn.b2481848') }}</span>
      <span v-if="view === 'home' && selectedBook" class="muted">
        {{ $t('learn.b5e57562') }}{{ selectedBook.name }}{{ $t('learn.0521aab7') }} {{ books.length }} {{ $t('learn.7bae701d') }}
      </span>
      <span v-else-if="view === 'detail'" class="muted">{{ words.length }} {{ $t('learn.f794949c') }}</span>
      <div style="flex: 1" />
      <template v-if="view === 'detail' && activeBook">
        <el-input v-model="query" :prefix-icon="Search" clearable :placeholder="$t('learn.7260b4ba')" style="width: 200px" />
        <el-button :icon="Download" :loading="exportingId === activeBook.id" @click="exportBook(activeBook)">
          {{ $t('learn.a69971d9') }}
        </el-button>
      </template>
    </div>

    <div class="page-scroll">
      <div class="page">
        <!-- 封面网格 -->
        <template v-if="view === 'home'">
          <div v-if="loading" class="state-box"><el-skeleton style="width: 100%" :rows="6" animated /></div>
          <div v-else-if="loadError" class="state-box"><el-empty :description="loadError" /></div>
          <div v-else class="wb-grid">
            <div
              v-for="b in books"
              :key="b.id"
              class="wb-card"
              :class="{ dragging: draggingId === b.id, 'is-selected': b.selected }"
              :data-id="b.id"
              :style="dragStyle(b)"
              @pointerdown="onCardPointerDown($event, b)"
              @click="openBook(b)"
            >
              <div class="wb-head">
                <span class="wb-name" :title="b.name">{{ b.name }}</span>
                <span v-if="b.selected" class="wb-tag">{{ $t('learn.38dbdf3a') }}</span>
              </div>
              <div class="wb-preview">
                <template v-if="b.preview.length">
                  <span v-for="w in b.preview" :key="w" class="wb-chip">{{ w }}</span>
                  <span v-if="b.wordCount > b.preview.length" class="wb-chip more">
                    +{{ b.wordCount - b.preview.length }}
                  </span>
                </template>
                <span v-else class="wb-empty-hint">{{ $t('learn.a7fa6870') }}</span>
              </div>
              <div class="wb-meta">
                <span>{{ b.wordCount }} {{ $t('learn.f794949c') }}</span>
                <span>{{ $t('learn.e4c74cd4') }} {{ formatDate(b.createdAt) }}</span>
              </div>
              <div class="wb-actions" @click.stop>
                <el-button
                  v-if="!b.selected"
                  text
                  size="small"
                  type="primary"
                  :icon="Star"
                  @click="chooseBook(b)"
                >{{ $t('learn.b820d856') }}</el-button>
                <el-button v-else text size="small" type="primary" :icon="StarFilled" disabled>{{ $t('learn.38dbdf3a') }}</el-button>
                <el-button text size="small" :icon="Edit" @click="renameBook(b)">{{ $t('learn.93e80936') }}</el-button>
                <el-button
                  text
                  size="small"
                  :icon="Download"
                  :loading="exportingId === b.id"
                  @click="exportBook(b)"
                >{{ $t('learn.9e546f96') }}</el-button>
                <el-button text size="small" type="danger" :icon="Delete" @click="removeBook(b)">{{ $t('learn.c390ca0b') }}</el-button>
              </div>
            </div>

            <div class="wb-card add" @click="createBook">
              <el-icon :size="22"><Plus /></el-icon>
              <span>{{ $t('learn.c616649f') }}</span>
            </div>
          </div>
          <div class="wb-hint">{{ $t('learn.802daedb') }}</div>
        </template>

        <!-- 本内生词列表 -->
        <template v-else>
          <div v-if="loading" class="state-box"><el-skeleton style="width: 100%" :rows="6" animated /></div>
          <div v-else-if="loadError" class="state-box"><el-empty :description="loadError" /></div>
          <el-empty
            v-else-if="!filtered.length"
            :description="query ? $t('learn.1a9e06e0') : $t('learn.34ee4853')"
          />
          <div v-else class="word-list">
            <div v-for="w in filtered" :key="w.id" class="word-card">
              <div class="w-head">
                <span class="w-word">{{ w.word }}</span>
                <span v-if="w.lemma && w.lemma !== w.word" class="w-lemma">{{ w.lemma }}</span>
                <span v-if="w.uk" class="w-phon">{{ $t('learn.2b3075e5') }}{{ w.uk }}/</span>
                <span v-if="w.us" class="w-phon">{{ $t('learn.1d9d249d') }}{{ w.us }}/</span>
                <span style="flex: 1" />
                <span class="w-date">{{ $t('learn.2562b15f') }} {{ w.createdAt }}</span>
                <el-button text size="small" :icon="Delete" type="danger" @click="remove(w)">{{ $t('learn.efffd568') }}</el-button>
              </div>
              <div v-if="w.definition" class="w-def">{{ w.definition }}</div>
              <div class="w-foot">
                <span class="w-from">{{ $t('learn.9bf818f5') }}{{ w.source || '—' }}</span>
              </div>
              <div
                v-if="w.taskTitle"
                class="w-src"
                :title="$t('learn.9f4f2479')"
                @click="router.push(withBack(`/player/${w.taskId}`, route.fullPath))"
              >
                {{ $t('learn.fdccdc3a') }}{{ w.taskTitle }}
              </div>
            </div>
          </div>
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
  gap: 12px;
  padding: 0 18px;
  background: var(--v2n-panel);
  border-bottom: 1px solid var(--v2n-border);
}
.page-title {
  font-weight: 600;
  color: var(--v2n-heading);
}
.muted {
  font-size: 12px;
  color: var(--v2n-text-dim);
}
.page-scroll {
  flex: 1;
  overflow-y: auto;
}
.page {
  max-width: 1080px;
  margin: 0 auto;
  padding: 18px;
}
.state-box {
  padding: 20px 0;
}

/* ---------- 封面网格 ---------- */
.wb-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(250px, 1fr));
  gap: 14px;
}
.wb-card {
  display: flex;
  flex-direction: column;
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 12px 14px;
  min-height: 170px;
  cursor: pointer;
  user-select: none;
  -webkit-user-select: none;
  -webkit-touch-callout: none;
  transition: box-shadow 0.2s, border-color 0.2s;
}
.wb-card:hover {
  border-color: var(--v2n-accent);
}
.wb-card.is-selected {
  border-color: var(--v2n-accent);
  box-shadow: 0 0 0 1px var(--v2n-accent) inset;
}
.wb-card.dragging {
  position: relative;
  z-index: 10;
  opacity: 0.92;
  cursor: grabbing;
  box-shadow: 0 12px 28px rgba(0, 0, 0, 0.22);
  transition: none;
  transform: scale(1.02);
}
.wb-card.add {
  align-items: center;
  justify-content: center;
  gap: 8px;
  border-style: dashed;
  color: var(--v2n-text-dim);
  min-height: 170px;
}
.wb-card.add:hover {
  color: var(--v2n-accent);
}
.wb-head {
  display: flex;
  align-items: center;
  gap: 8px;
}
.wb-name {
  font-size: 15.5px;
  font-weight: 700;
  color: var(--v2n-heading);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wb-tag {
  flex: none;
  font-size: 11px;
  line-height: 1;
  padding: 4px 8px;
  border-radius: 999px;
  background: var(--v2n-accent);
  color: #fff;
}
.wb-preview {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  align-content: flex-start;
  margin-top: 10px;
  min-height: 54px;
}
.wb-chip {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  line-height: 1.5;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--v2n-panel-2);
  color: var(--v2n-text);
}
.wb-chip.more {
  color: var(--v2n-text-dim);
}
.wb-empty-hint {
  font-size: 12px;
  color: var(--v2n-text-dim);
  line-height: 1.6;
}
.wb-meta {
  display: flex;
  gap: 12px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
.wb-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 2px;
  margin-top: auto;
  padding-top: 6px;
}
.wb-actions .el-button {
  margin-left: 0;
  padding: 4px 6px;
}
.wb-hint {
  margin-top: 14px;
  font-size: 12px;
  color: var(--v2n-text-dim);
  text-align: center;
}

/* ---------- 本内生词列表 ---------- */
.word-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.word-card {
  background: var(--v2n-panel);
  border: 1px solid var(--v2n-border);
  border-radius: 10px;
  padding: 10px 14px;
}
.w-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
  flex-wrap: wrap;
}
.w-word {
  font-size: 17px;
  font-weight: 700;
  color: var(--v2n-heading);
}
.w-lemma {
  font-size: 12.5px;
  color: var(--v2n-text-dim);
}
.w-phon {
  font-size: 12.5px;
  color: var(--v2n-text-dim);
}
.w-date {
  font-size: 12px;
  color: var(--v2n-text-dim);
  font-variant-numeric: tabular-nums;
}
.w-def {
  margin-top: 6px;
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--v2n-text);
  white-space: pre-wrap;
  word-break: break-word;
}
.w-foot {
  display: flex;
  justify-content: flex-end;
  margin-top: 4px;
}
.w-from {
  font-size: 11.5px;
  color: var(--v2n-text-dim);
}
.w-src {
  margin-top: 6px;
  font-size: 12px;
  color: var(--v2n-accent);
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.w-src:hover {
  text-decoration: underline;
}

/* ---------- 手机端：detail 顶栏（返回+标题+200px 搜索框+导出钮 ≈480px）必溢出，改可换行、搜索框占满剩余 ---------- */
@media (max-width: 768px) {
  .topbar {
    height: auto;
    min-height: 52px;
    flex-wrap: wrap;
    row-gap: 6px;
    padding: 8px 12px;
  }
  .page-title {
    flex: 1;
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .topbar .el-input {
    flex: 1 1 140px;
    width: auto !important; /* 覆盖内联固定 200px */
    order: 5; /* 搜索框+导出按钮换到第二行，标题行不被挤压 */
  }
  .topbar .el-button {
    order: 6;
  }
  .page {
    padding: 12px;
  }
  .wb-grid {
    grid-template-columns: repeat(auto-fill, minmax(min(100%, 250px), 1fr));
  }
}
</style>
